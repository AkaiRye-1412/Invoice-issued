package com.invoice.grabber.infra.mail;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Properties;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import jakarta.mail.Folder;
import jakarta.mail.Session;
import jakarta.mail.Store;

/**
 * 用假 IMAP 服务器验证"只取那一段、并且解掉 base64"。
 *
 * <p>这两个点只有跑真协议才看得见：
 * <ul>
 *   <li>发的是 {@code BODY.PEEK[2]}（第 2 段），不是 {@code BODY[]}（整封）；发错就等于把整封
 *       邮件连同所有附件又拉了一遍；</li>
 *   <li>拿到的字节是 PDF 本体，不是 base64 文本。附件用 {@code getInputStream()} 读到的是
 *       编码后的内容，只有走 {@code getContent()} 才会解码。</li>
 * </ul>
 */
class JakartaAttachmentFetcherTest {

    private static final byte[] PDF_BYTES =
            ("%PDF-1.7\n1 0 obj\n<< /Type /Catalog >>\nendobj\ntrailer\n%%EOF\n").getBytes(StandardCharsets.UTF_8);
    private static final byte[] JPG_BYTES = new byte[] {(byte) 0xFF, (byte) 0xD8, 0x01, 0x02, (byte) 0xFF, (byte) 0xD9};

    private FakeImapServer server;
    private MailConnection connection;

    @BeforeEach
    void startServer() throws Exception {
        server = new FakeImapServer();
        server.start();
        server.setMessages(List.of(mail(101)));
        connection = connect();
    }

    @AfterEach
    void stop() {
        if (connection != null) {
            connection.close();
        }
        server.close();
    }

    @Test
    @DisplayName("取第 1 个 PDF：只发 BODY.PEEK[2]，得到解码后的 PDF 本体")
    void fetchesOnlyTheTargetSectionAndDecodes() throws Exception {
        try (InputStream in = new JakartaAttachmentFetcher(connection).open(101L, 1)) {
            assertArrayEquals(PDF_BYTES, in.readAllBytes());
        }

        assertTrue(server.hasCommandMatching("BODY\\.PEEK\\[2\\]"), "应只取第 2 段，实际：" + server.commands());
        assertFalse(server.anyCommandContains("BODY[]"), "不能拉整封邮件");
        assertFalse(server.anyCommandContains("RFC822"), "不能拉整封邮件");
        assertFalse(server.hasCommandMatching("BODY\\.PEEK\\[1\\]"), "不该取正文那一段");
        assertFalse(server.hasCommandMatching("BODY\\.PEEK\\[3\\]"), "不该取图片那一段");
    }

    @Test
    @DisplayName("序号 2 对应第 3 段（正文不算附件，但占 MIME 段号）")
    void secondAttachmentMapsToThirdSection() throws Exception {
        try (InputStream in = new JakartaAttachmentFetcher(connection).open(101L, 2)) {
            assertArrayEquals(JPG_BYTES, in.readAllBytes());
        }

        assertTrue(server.hasCommandMatching("BODY\\.PEEK\\[3\\]"), "应取第 3 段，实际：" + server.commands());
    }

    @Test
    @DisplayName("序号超出范围：判 GONE（单条失败），不冒充连接失效")
    void indexOutOfRangeIsGone() {
        AttachmentFetchException e = assertThrows(AttachmentFetchException.class,
                () -> new JakartaAttachmentFetcher(connection).open(101L, 9));

        assertEquals(AttachmentFetchException.Kind.GONE, e.kind());
        assertTrue(e.getMessage().contains("附件在邮件中已不存在"), e.getMessage());
    }

    @Test
    @DisplayName("邮件已被删除：判 GONE，继续下一个，不中止整轮")
    void missingMailIsGone() {
        AttachmentFetchException e = assertThrows(AttachmentFetchException.class,
                () -> new JakartaAttachmentFetcher(connection).open(999L, 1));

        assertEquals(AttachmentFetchException.Kind.GONE, e.kind());
    }

    @Test
    @DisplayName("连接已关闭：判 CONNECTION_LOST，由编排层中止本轮")
    void closedConnectionIsConnectionLost() {
        connection.close();

        AttachmentFetchException e = assertThrows(AttachmentFetchException.class,
                () -> new JakartaAttachmentFetcher(connection).open(101L, 1));

        assertEquals(AttachmentFetchException.Kind.CONNECTION_LOST, e.kind());
    }

    // ------------------------------------------------------------------ 夹具

    /** multipart/mixed：正文 + 一个 PDF（base64）+ 一个图片（base64）。 */
    private static FakeImapServer.Mail mail(long uid) {
        byte[] pdfEncoded = Base64.getEncoder().encode(PDF_BYTES);
        byte[] jpgEncoded = Base64.getEncoder().encode(JPG_BYTES);
        byte[] text = "这是一封测试邮件".getBytes(StandardCharsets.UTF_8);

        Map<String, byte[]> sections = new LinkedHashMap<>();
        sections.put("1", text);
        sections.put("2", pdfEncoded);
        sections.put("3", jpgEncoded);

        String bodyStructure = "("
                + "(\"TEXT\" \"PLAIN\" (\"CHARSET\" \"UTF-8\") NIL NIL \"7BIT\" " + text.length + " 1 NIL NIL NIL NIL)"
                + "(\"APPLICATION\" \"PDF\" (\"NAME\" \"invoice.pdf\") NIL NIL \"BASE64\" "
                + pdfEncoded.length + " NIL (\"ATTACHMENT\" (\"FILENAME\" \"invoice.pdf\")) NIL NIL)"
                + "(\"IMAGE\" \"JPEG\" (\"NAME\" \"logo.jpg\") NIL NIL \"BASE64\" "
                + jpgEncoded.length + " NIL (\"INLINE\" (\"FILENAME\" \"logo.jpg\")) NIL NIL)"
                + " \"MIXED\" (\"BOUNDARY\" \"b1\") NIL NIL NIL)";

        return new FakeImapServer.Mail(uid, "10-Nov-2026 09:00:00 +0800",
                "(NIL \"发票\" ((\"Invoice\" NIL \"billing\" \"meituan.com\")) NIL NIL NIL NIL NIL NIL NIL)",
                bodyStructure, sections);
    }

    private MailConnection connect() throws Exception {
        Properties props = new Properties();
        props.put("mail.store.protocol", "imap");
        props.put("mail.imap.host", "127.0.0.1");
        props.put("mail.imap.port", String.valueOf(server.port()));
        props.put("mail.imap.connectiontimeout", "3000");
        props.put("mail.imap.timeout", "5000");
        // 与真实连接一致（JakartaMailConnector 里就是这么设的）
        props.put("mail.imap.partialfetch", "true");
        props.put("mail.imap.peek", "true");
        Session session = Session.getInstance(props);
        Store store = session.getStore("imap");
        store.connect("127.0.0.1", server.port(), "tester", "code");
        Folder inbox = store.getFolder(MailEndpoint.INBOX);
        inbox.open(Folder.READ_ONLY);
        return new JakartaMailConnection(store, inbox);
    }
}
