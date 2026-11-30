package com.invoice.grabber.service.config;

import java.util.List;

import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.invoice.grabber.common.BizException;
import com.invoice.grabber.common.ErrorCode;
import com.invoice.grabber.dto.ConfigSaveRequest;
import com.invoice.grabber.dto.ViewDtos;
import com.invoice.grabber.entity.ConfigEntity;
import com.invoice.grabber.infra.dpapi.DpapiCrypto;
import com.invoice.grabber.infra.mail.MailCredentials;
import com.invoice.grabber.infra.mail.MailErrors;
import com.invoice.grabber.mapper.ConfigMapper;
import com.invoice.grabber.service.filter.FilterCriteria;

/**
 * 配置读写（M1）。
 *
 * <p>三条不可动摇的约定：
 * <ul>
 *   <li>授权码只以 DPAPI 密文入库，任何出口都不返回明文（API-05 / DB-41）</li>
 *   <li>提交空授权码 = 保留原密文；换邮箱时空授权码被拒（评审 D4）</li>
 *   <li>保存目录必须实测可写（04 §3.3 规则 2），与抓取前预检同一条规则</li>
 * </ul>
 */
@Service
public class ConfigService {

    private static final int CONFIG_ID = 1;

    private final ConfigMapper configMapper;
    private final ObjectMapper json;

    public ConfigService(ConfigMapper configMapper, ObjectMapper json) {
        this.configMapper = configMapper;
        this.json = json;
    }

    public ViewDtos.ConfigView get() {
        ConfigEntity e = configMapper.selectById(CONFIG_ID);
        if (e == null) {
            return new ViewDtos.ConfigView("", false, List.of(), List.of(), null, null, "");
        }
        return new ViewDtos.ConfigView(
                nvl(e.getMailAccount()),
                e.getAuthCode() != null && !e.getAuthCode().isBlank(),
                parseArray(e.getSenders()),
                parseArray(e.getKeywords()),
                e.getDateFrom(),
                e.getDateTo(),
                nvl(e.getSaveDir()));
    }

    /**
     * 保存整套配置（单行 UPDATE）。
     *
     * @return 更新后的 updatedAt 毫秒时间戳
     */
    public long save(ConfigSaveRequest req) {
        String mail = req.mailAccount().trim();
        String authCode = req.authCode() == null ? "" : req.authCode().trim();
        String saveDir = req.saveDir().trim();

        ConfigEntity current = configMapper.selectById(CONFIG_ID);
        String storedMail = current == null ? "" : nvl(current.getMailAccount());
        String storedCipher = current == null ? "" : nvl(current.getAuthCode());
        boolean hasStoredCode = !storedCipher.isBlank();

        ConfigValidator.validate(req, authCode, storedMail, hasStoredCode);
        DirectoryProbe.requireWritable(saveDir);

        String cipher = authCode.isEmpty() ? storedCipher : encrypt(authCode);
        List<String> senders = normalize(req.senders());
        List<String> keywords = normalize(req.keywords());
        long now = System.currentTimeMillis();

        if (current == null) {
            ConfigEntity entity = new ConfigEntity();
            entity.setId(CONFIG_ID);
            entity.setMailAccount(mail);
            entity.setAuthCode(cipher);
            entity.setSenders(toJson(senders));
            entity.setKeywords(toJson(keywords));
            entity.setDateFrom(req.dateFrom());
            entity.setDateTo(req.dateTo());
            entity.setSaveDir(saveDir);
            entity.setCreatedAt(now);
            entity.setUpdatedAt(now);
            configMapper.insert(entity);
        } else {
            // 用显式 set 而非 updateById：MyBatis-Plus 默认忽略 null 字段，
            // 那样"把日期范围清空"就写不进去，用户会看到旧日期又回来了。
            configMapper.update(null, Wrappers.<ConfigEntity>lambdaUpdate()
                    .eq(ConfigEntity::getId, CONFIG_ID)
                    .set(ConfigEntity::getMailAccount, mail)
                    .set(ConfigEntity::getAuthCode, cipher)
                    .set(ConfigEntity::getSenders, toJson(senders))
                    .set(ConfigEntity::getKeywords, toJson(keywords))
                    .set(ConfigEntity::getDateFrom, req.dateFrom())
                    .set(ConfigEntity::getDateTo, req.dateTo())
                    .set(ConfigEntity::getSaveDir, saveDir)
                    .set(ConfigEntity::getUpdatedAt, now));
        }
        return now;
    }

    /**
     * 取本轮登录凭据（04 §3.5 业务规则 2）：缺邮箱/授权码 → {@code 2003}，解不开密文 → {@code 3003}。
     *
     * <p>必须<b>在进入状态机之前</b>调用：{@code 3003} 是"本机环境变了"这种同步就能判定的问题，
     * 让用户在点开始的一瞬间就知道要重填，而不是等 SSE 推个 {@code aborted}。
     */
    public MailCredentials requireCredentials() {
        return credentialsOf(configMapper.selectById(CONFIG_ID));
    }

    /**
     * 取一轮抓取所需的完整配置快照（04 §3.5 规则 3 / Q2）。
     *
     * <p>与 {@link #requireCredentials()} 同源校验：缺邮箱/授权码 → {@code 2003}，
     * 密文解不开 → {@code 3003}，两者都在进入状态机之前同步抛出。
     * 保存目录只做原值透传，可用性由预检阶段实测（{@code 5001} → {@code PRECHECK_FAIL}）。
     */
    public GrabSettings loadSettings() {
        ConfigEntity e = configMapper.selectById(CONFIG_ID);
        MailCredentials credentials = credentialsOf(e);
        FilterCriteria criteria = e == null
                ? FilterCriteria.all()
                : new FilterCriteria(parseArray(e.getSenders()), parseArray(e.getKeywords()),
                        e.getDateFrom(), e.getDateTo());
        return new GrabSettings(credentials, criteria, e == null ? "" : nvl(e.getSaveDir()));
    }

    private MailCredentials credentialsOf(ConfigEntity e) {
        String account = e == null ? "" : nvl(e.getMailAccount()).trim();
        String cipher = e == null ? "" : nvl(e.getAuthCode()).trim();
        if (account.isEmpty() || cipher.isEmpty()) {
            throw new BizException(ErrorCode.CONFIG_INCOMPLETE, ErrorCode.messageOf(ErrorCode.CONFIG_INCOMPLETE));
        }

        String plain;
        try {
            if (!DpapiCrypto.supported()) {
                throw new IllegalStateException("当前系统不是 Windows，无法解密 DPAPI 密文");
            }
            plain = DpapiCrypto.decrypt(cipher);
        } catch (IllegalStateException ex) {
            // 换机器 / 换 Windows 用户 / 库被拷走：只能重填，不能当"授权码错了"（评审 E3）
            throw MailErrors.undecryptable(ex);
        }
        if (plain.isBlank()) {
            throw new BizException(ErrorCode.CONFIG_INCOMPLETE, ErrorCode.messageOf(ErrorCode.CONFIG_INCOMPLETE));
        }
        return new MailCredentials(account, plain);
    }

    private String encrypt(String plain) {
        if (!DpapiCrypto.supported()) {
            throw new BizException(ErrorCode.SERVER_ERROR,
                    "当前系统不支持安全存储授权码（仅支持 Windows）", HttpStatus.INTERNAL_SERVER_ERROR);
        }
        return DpapiCrypto.encrypt(plain);
    }

    /** 去掉空项并 trim：界面上多打的逗号不该变成一条空的关键词。 */
    private static List<String> normalize(List<String> raw) {
        if (raw == null) {
            return List.of();
        }
        return raw.stream()
                .filter(v -> v != null && !v.trim().isEmpty())
                .map(String::trim)
                .distinct()
                .toList();
    }

    private String toJson(List<String> values) {
        try {
            return json.writeValueAsString(values);
        } catch (Exception ex) {
            throw new IllegalStateException("配置序列化失败", ex);
        }
    }

    private List<String> parseArray(String raw) {
        if (raw == null || raw.isBlank()) {
            return List.of();
        }
        try {
            return json.readValue(raw, new TypeReference<List<String>>() {
            });
        } catch (Exception ex) {
            // 库里的 JSON 损坏时按"不限"处理，避免整个配置页读不出来
            return List.of();
        }
    }

    private static String nvl(String value) {
        return value == null ? "" : value;
    }
}
