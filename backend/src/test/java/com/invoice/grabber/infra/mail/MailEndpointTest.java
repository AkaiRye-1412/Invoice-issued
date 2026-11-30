package com.invoice.grabber.infra.mail;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/** 端点常量与超时口径（IC1 / 01 §二 M2）。 */
class MailEndpointTest {

    @Test
    @DisplayName("QQ 端点固定：imap.qq.com:993，登录 10s，读 60s")
    void qqEndpointContract() {
        assertEquals("imap.qq.com", MailEndpoint.QQ.host());
        assertEquals(993, MailEndpoint.QQ.port());
        assertEquals(10_000, MailEndpoint.QQ.loginTimeoutMs());
        assertEquals(60_000, MailEndpoint.QQ.readTimeoutMs());
        assertEquals("INBOX", MailEndpoint.INBOX);
    }

    @Test
    @DisplayName("非法端点直接失败，不留到运行期")
    void rejectsInvalidEndpoint() {
        assertThrows(IllegalArgumentException.class, () -> new MailEndpoint("", 993, 1000, 1000));
        assertThrows(IllegalArgumentException.class, () -> new MailEndpoint("h", 0, 1000, 1000));
        assertThrows(IllegalArgumentException.class, () -> new MailEndpoint("h", 993, 0, 1000));
    }
}
