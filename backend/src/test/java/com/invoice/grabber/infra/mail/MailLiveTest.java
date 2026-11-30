package com.invoice.grabber.infra.mail;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.net.InetSocketAddress;
import java.net.Socket;

import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import com.invoice.grabber.common.BizException;
import com.invoice.grabber.common.ErrorCode;

/**
 * 真实 QQ 邮箱联调（默认跳过，避免每次构建都打外网）。
 *
 * <p>用法：
 * <pre>
 * INVOICE_TEST_NETWORK=1 mvn test -Dtest=MailLiveTest
 * INVOICE_TEST_NETWORK=1 INVOICE_TEST_MAIL=xxx@qq.com INVOICE_TEST_AUTH_CODE=xxxx mvn test -Dtest=MailLiveTest
 * </pre>
 * 只设 {@code INVOICE_TEST_NETWORK=1} 时只跑"错误凭据应为 3001"这一条，
 * 用来确认 TLS 握手、证书校验与错误归口是对的。
 */
class MailLiveTest {

    private static boolean networkEnabled() {
        return "1".equals(System.getenv("INVOICE_TEST_NETWORK"));
    }

    private static boolean canReachQq() {
        try (Socket socket = new Socket()) {
            socket.connect(new InetSocketAddress("imap.qq.com", 993), 3_000);
            return true;
        } catch (Exception ex) {
            return false;
        }
    }

    @Test
    @DisplayName("错误授权码 → 3001（验证 TLS + 证书校验 + 错误归口）")
    void wrongAuthCodeIs3001() {
        Assumptions.assumeTrue(networkEnabled(), "未设置 INVOICE_TEST_NETWORK=1，跳过外网用例");
        Assumptions.assumeTrue(canReachQq(), "无法连通 imap.qq.com，跳过");

        try (JakartaMailConnector connector = new JakartaMailConnector(MailEndpoint.QQ)) {
            BizException ex = assertThrows(BizException.class,
                    () -> connector.connect(new MailCredentials("invoice-grabber-test@qq.com", "definitely-wrong")));
            assertEquals(ErrorCode.AUTH_INVALID, ex.getCode(), "错误凭据应判 3001，实际消息：" + ex.getMessage());
        }
    }

    @Test
    @DisplayName("真实授权码 → 能连上并打开只读收件箱")
    void realAuthCodeConnects() throws Exception {
        String account = System.getenv("INVOICE_TEST_MAIL");
        String code = System.getenv("INVOICE_TEST_AUTH_CODE");
        Assumptions.assumeTrue(account != null && !account.isBlank() && code != null && !code.isBlank(),
                "未设置 INVOICE_TEST_MAIL / INVOICE_TEST_AUTH_CODE，跳过真实登录");
        Assumptions.assumeTrue(canReachQq(), "无法连通 imap.qq.com，跳过");

        try (MailConnection connection = new JakartaMailConnector(MailEndpoint.QQ)
                .connect(new MailCredentials(account, code))) {
            assertTrue(connection.isOpen(), "连接应处于可用状态");
            assertTrue(connection.inbox().exists(), "收件箱应存在");
            assertEquals("INBOX", connection.inbox().getName());
            assertTrue(connection.inbox().isOpen(), "收件箱应已以只读方式打开");
        }
    }
}
