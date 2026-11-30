package com.invoice.grabber.infra.mail;

/**
 * IMAP 端点与超时参数（IC1：硬编码，不提供界面/配置入口）。
 *
 * <p>做成 record 而不是散落的常量，只为一件事：测试能构造"不可达端点"来验证
 * {@code 3002} 的归类，生产环境只会用 {@link #QQ}。
 *
 * @param host              主机名
 * @param port              端口（imaps 默认 993，隐式 TLS）
 * @param loginTimeoutMs    连接 + 登录的总上限（01 §二 M2：10s）
 * @param readTimeoutMs     单次 socket 读上限（01 §二 M2：60s，非总时长）
 */
public record MailEndpoint(String host, int port, int loginTimeoutMs, int readTimeoutMs) {

    /** QQ 邮箱：imaps 直连，不走 STARTTLS；证书必须校验主机名。 */
    public static final MailEndpoint QQ = new MailEndpoint("imap.qq.com", 993, 10_000, 60_000);

    /** 收件箱固定为 INBOX（R1：只看收件箱，不看其他文件夹）。 */
    public static final String INBOX = "INBOX";

    public MailEndpoint {
        if (host == null || host.isBlank()) {
            throw new IllegalArgumentException("IMAP 主机不能为空");
        }
        if (port <= 0 || port > 65535) {
            throw new IllegalArgumentException("IMAP 端口不合法：" + port);
        }
        if (loginTimeoutMs <= 0 || readTimeoutMs <= 0) {
            throw new IllegalArgumentException("超时必须为正数");
        }
    }
}
