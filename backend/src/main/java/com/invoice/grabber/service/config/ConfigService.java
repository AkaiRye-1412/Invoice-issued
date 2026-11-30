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
import com.invoice.grabber.mapper.ConfigMapper;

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
