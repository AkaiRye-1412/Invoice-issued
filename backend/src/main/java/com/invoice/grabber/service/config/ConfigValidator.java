package com.invoice.grabber.service.config;

import java.util.List;
import java.util.regex.Pattern;

import org.springframework.http.HttpStatus;

import com.invoice.grabber.common.BizException;
import com.invoice.grabber.common.ErrorCode;
import com.invoice.grabber.dto.ConfigSaveRequest;

/**
 * 配置保存的业务校验（04 §3.3 业务规则 1/3、06 §2.1 与 §2.3）。
 *
 * <p>与 Bean Validation 的分工：{@code @NotBlank / @Email} 管单字段形态，
 * 这里管跨字段规则与"提示里要带具体值"的逐项校验。两者都归 {@code 1001 + HTTP 400}。
 *
 * <p>本类不碰数据库、不碰文件系统，便于单测覆盖（见 ConfigValidatorTest）。
 */
public final class ConfigValidator {

    /** 06 §2.2 状态 C 的文案，前后端必须逐字一致。 */
    public static final String MAIL_CHANGED_NEED_AUTH_CODE = "更换邮箱后必须重新填写授权码";
    public static final String AUTH_CODE_REQUIRED = "请填写授权码";

    private static final Pattern EMAIL = Pattern.compile("^[^@\\s]+@[^@\\s]+\\.[^@\\s]+$");
    private static final int MAX_ITEMS = 50;
    private static final int MAX_KEYWORD_LENGTH = 50;

    private ConfigValidator() {
    }

    /**
     * @param incomingAuthCode 已 trim 的授权码，空串表示"保持原值"
     * @param storedMail       库中已存邮箱，空串表示尚未配置过
     * @param hasStoredCode    库中是否已有密文
     */
    public static void validate(ConfigSaveRequest req,
                               String incomingAuthCode,
                               String storedMail,
                               boolean hasStoredCode) {
        checkAuthCode(req.mailAccount().trim(), incomingAuthCode, storedMail, hasStoredCode);
        checkSenders(req.senders());
        checkKeywords(req.keywords());
        checkDateRange(req.dateFrom(), req.dateTo());
    }

    private static void checkAuthCode(String mail, String authCode, String storedMail, boolean hasStoredCode) {
        if (!authCode.isEmpty()) {
            // 非空即"重填"，长度已由 Bean Validation 兜住
            return;
        }
        if (!hasStoredCode) {
            // 06 T1：首次使用留空保存 → 拦下（这不是"沿用原值"，而是根本没有值）
            throw invalid(AUTH_CODE_REQUIRED);
        }
        if (!storedMail.isEmpty() && !storedMail.equalsIgnoreCase(mail)) {
            // 评审 D4：授权码是账号级凭据，换号沿用旧密文必然 3001
            throw invalid(MAIL_CHANGED_NEED_AUTH_CODE);
        }
    }

    private static void checkSenders(List<String> senders) {
        List<String> items = clean(senders);
        if (items.size() > MAX_ITEMS) {
            throw invalid("发件人最多 50 个");
        }
        for (String item : items) {
            if (!EMAIL.matcher(item).matches()) {
                throw invalid("发件人「" + item + "」格式不正确");
            }
        }
    }

    private static void checkKeywords(List<String> keywords) {
        List<String> items = clean(keywords);
        if (items.size() > MAX_ITEMS) {
            throw invalid("关键词最多 50 个");
        }
        for (String item : items) {
            if (item.length() > MAX_KEYWORD_LENGTH) {
                throw invalid("关键词「" + item + "」长度不能超过 50");
            }
        }
    }

    private static void checkDateRange(Long from, Long to) {
        // 评审 D3：闭区间毫秒比较；dateFrom == dateTo 合法（只抓那一天全天）
        if (from != null && to != null && from > to) {
            throw invalid("起始日期不能晚于结束日期");
        }
    }

    /** 去掉首尾空白与空项（界面允许 "a,,b" 这类多打的逗号）。 */
    private static List<String> clean(List<String> raw) {
        if (raw == null) {
            return List.of();
        }
        return raw.stream()
                .filter(v -> v != null && !v.trim().isEmpty())
                .map(String::trim)
                .toList();
    }

    private static BizException invalid(String message) {
        return new BizException(ErrorCode.PARAM_INVALID, message, HttpStatus.BAD_REQUEST);
    }
}
