package com.invoice.grabber.service.config;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Collections;
import java.util.List;
import java.util.stream.IntStream;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;

import com.invoice.grabber.common.BizException;
import com.invoice.grabber.common.ErrorCode;
import com.invoice.grabber.dto.ConfigSaveRequest;

/** 覆盖 04 §3.3 的跨字段规则与 06 §2.1 的逐项校验（纯逻辑，不起 Spring）。 */
class ConfigValidatorTest {

    private static final String MAIL = "88888888@qq.com";
    private static final String DIR = "D:\\发票\\2026";

    private static ConfigSaveRequest req(String mail, String authCode, List<String> senders,
                                         List<String> keywords, Long from, Long to) {
        return new ConfigSaveRequest(mail, authCode, senders, keywords, from, to, DIR);
    }

    private static ConfigSaveRequest ok(String mail, String authCode) {
        return req(mail, authCode, null, null, null, null);
    }

    private static BizException fail(ConfigSaveRequest request, String storedMail, boolean hasCode) {
        BizException ex = assertThrows(BizException.class,
                () -> ConfigValidator.validate(request, request.authCode().trim(), storedMail, hasCode));
        assertEquals(ErrorCode.PARAM_INVALID, ex.getCode());
        assertEquals(HttpStatus.BAD_REQUEST, ex.getStatus());
        return ex;
    }

    @Test
    @DisplayName("首次使用、授权码留空 → 请填写授权码（06 T1）")
    void firstUseWithoutAuthCode() {
        BizException ex = fail(ok(MAIL, ""), "", false);
        assertEquals("请填写授权码", ex.getMessage());
    }

    @Test
    @DisplayName("换邮箱且授权码留空 → 拒绝（评审 D4 / 06 T3）")
    void changeMailWithoutAuthCode() {
        BizException ex = fail(ok("new@qq.com", ""), MAIL, true);
        assertEquals(ConfigValidator.MAIL_CHANGED_NEED_AUTH_CODE, ex.getMessage());
    }

    @Test
    @DisplayName("换邮箱但填了授权码 → 通过")
    void changeMailWithAuthCode() {
        assertDoesNotThrow(() -> ConfigValidator.validate(ok("new@qq.com", "abcd1234"), "abcd1234", MAIL, true));
    }

    @Test
    @DisplayName("只改筛选条件、授权码留空 → 通过（06 T2）")
    void keepAuthCodeWhenMailUnchanged() {
        assertDoesNotThrow(() -> ConfigValidator.validate(ok(MAIL, ""), "", MAIL, true));
    }

    @Test
    @DisplayName("邮箱大小写不同不算换号（避免误判要求重填）")
    void mailCaseInsensitive() {
        assertDoesNotThrow(() -> ConfigValidator.validate(ok("88888888@QQ.COM", ""), "", MAIL, true));
    }

    @Test
    @DisplayName("起始日期晚于结束日期 → 1001")
    void dateRangeInverted() {
        BizException ex = fail(req(MAIL, "code", null, null, 2_000L, 1_000L), MAIL, true);
        assertEquals("起始日期不能晚于结束日期", ex.getMessage());
    }

    @Test
    @DisplayName("同一天（from == to）合法（评审 D3）")
    void sameDayAllowed() {
        assertDoesNotThrow(() -> ConfigValidator.validate(req(MAIL, "code", null, null, 5_000L, 5_000L), "code", MAIL, true));
    }

    @Test
    @DisplayName("发件人格式错误 → 提示带具体值")
    void senderFormat() {
        BizException ex = fail(req(MAIL, "code", List.of("not-a-mail"), null, null, null), MAIL, true);
        assertEquals("发件人「not-a-mail」格式不正确", ex.getMessage());
    }

    @Test
    @DisplayName("多余逗号产生的空项被忽略，不算格式错误")
    void blankSenderIgnored() {
        assertDoesNotThrow(() -> ConfigValidator.validate(
                req(MAIL, "code", List.of("a@b.com", "", "  "), null, null, null), "code", MAIL, true));
    }

    @Test
    @DisplayName("发件人超过 50 个 → 拒绝")
    void tooManySenders() {
        List<String> many = IntStream.range(0, 51).mapToObj(i -> "user" + i + "@a.com").toList();
        BizException ex = fail(req(MAIL, "code", many, null, null, null), MAIL, true);
        assertEquals("发件人最多 50 个", ex.getMessage());
    }

    @Test
    @DisplayName("关键词超过 50 字符 → 拒绝")
    void keywordTooLong() {
        String longOne = "发".repeat(51);
        BizException ex = fail(req(MAIL, "code", null, List.of(longOne), null, null), MAIL, true);
        assertTrue(ex.getMessage().contains("长度不能超过 50"));
    }

    @Test
    @DisplayName("空列表 = 不限，合法")
    void emptyFiltersAllowed() {
        assertDoesNotThrow(() -> ConfigValidator.validate(
                req(MAIL, "code", Collections.emptyList(), Collections.emptyList(), null, null), "code", MAIL, true));
    }
}
