package com.invoice.grabber.infra.mail;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.net.ServerSocket;
import java.net.Socket;
import java.util.Properties;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import com.invoice.grabber.common.BizException;
import com.invoice.grabber.common.ErrorCode;

import jakarta.mail.Session;

/**
 * 连接失败路径（不依赖外网、不依赖真实账号）。
 *
 * <p>真实登录成功无法在单测里覆盖（需要真授权码），由 {@code MailLiveTest} 用环境变量按需验证。
 */
class JakartaMailConnectorTest {

    private static MailCredentials creds() {
        return new MailCredentials("tester@qq.com", "fake-code");
    }

    @Test
    @DisplayName("端口无人监听 → 3002（而不是 3001 或 500）")
    void refusedConnectionMapsTo3002() {
        MailEndpoint endpoint = new MailEndpoint("127.0.0.1", 1, 2_000, 2_000);
        try (JakartaMailConnector connector = new JakartaMailConnector(endpoint)) {
            BizException ex = assertThrows(BizException.class, () -> connector.connect(creds()));
            assertEquals(ErrorCode.MAIL_UNREACHABLE, ex.getCode());
        }
    }

    @Test
    @DisplayName("TCP 通了但不回话 → 到登录上限就收敛为 3002，不会挂死")
    void silentServerHitsLoginTimeout() throws IOException, InterruptedException {
        try (ServerSocket server = new ServerSocket(0)) {
            Thread acceptor = new Thread(() -> {
                try (Socket socket = server.accept()) {
                    Thread.sleep(5_000);
                } catch (Exception ignored) {
                    // 测试结束时的正常中断
                }
            }, "silent-imap");
            acceptor.setDaemon(true);
            acceptor.start();

            MailEndpoint endpoint = new MailEndpoint("127.0.0.1", server.getLocalPort(), 600, 5_000);
            long started = System.currentTimeMillis();
            try (JakartaMailConnector connector = new JakartaMailConnector(endpoint)) {
                BizException ex = assertThrows(BizException.class, () -> connector.connect(creds()));
                assertEquals(ErrorCode.MAIL_UNREACHABLE, ex.getCode());
            }
            long elapsed = System.currentTimeMillis() - started;

            // 上限 600ms，给调度留余量；关键是远小于 socket 读超时的 5s
            assertTrue(elapsed < 3_000, "登录阶段必须在自身超时内收敛，实际耗时 " + elapsed + "ms");
        }
    }

    @Test
    @DisplayName("会话属性：必须校验证书主机名，且两个超时分别落到连接与读")
    void sessionProperties() {
        try (JakartaMailConnector connector = new JakartaMailConnector(MailEndpoint.QQ)) {
            Properties props = connector.buildSession().getProperties();
            assertEquals("true", props.get("mail.imaps.ssl.enable"));
            assertEquals("true", props.get("mail.imaps.ssl.checkserveridentity"), "JavaMail 默认不校验主机名，必须显式打开");
            assertEquals("10000", props.get("mail.imaps.connectiontimeout"));
            assertEquals("60000", props.get("mail.imaps.timeout"));
            assertEquals("imap.qq.com", props.get("mail.imaps.host"));
            assertEquals("993", props.get("mail.imaps.port"));
            // R18：取附件内容用 BODY.PEEK，不能因为下载而把邮件标为已读
            assertEquals("true", props.get("mail.imaps.peek"), "下载附件必须 PEEK，否则会改服务端邮件状态");
        }
    }

    @Test
    @DisplayName("会话能拿到 imaps provider（依赖是否真的在 classpath 上）")
    void providerAvailable() throws Exception {
        Session session = new JakartaMailConnector(MailEndpoint.QQ).buildSession();
        assertEquals("imaps", session.getStore("imaps").getURLName().getProtocol());
    }
}
