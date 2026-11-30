package com.invoice.grabber.infra.mail;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.List;
import java.util.Properties;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import jakarta.mail.Folder;
import jakarta.mail.Session;
import jakarta.mail.Store;

/**
 * 用本地假 IMAP 服务器跑通扫描器的完整协议路径（不走 TLS、不走外网）。
 *
 * <p>断言重点不是"解析对不对"（那是 {@link JakartaMailboxReaderParsingTest} 的事），
 * 而是"客户端到底发了什么命令"——有没有多拉正文、SEARCH 日期有没有放宽、稀疏候选有没有退化成整箱。
 */
class JakartaMailboxReaderImapTest {

    private FakeImapServer server;

    @BeforeEach
    void startServer() throws IOException {
        server = new FakeImapServer();
        server.start();
        server.setMessages(threeMails());
    }

    @AfterEach
    void stopServer() {
        server.close();
    }

    private static List<FakeImapServer.Mail> threeMails() {
        String pdfPart = "(\"APPLICATION\" \"PDF\" (\"NAME\" \"invoice.pdf\") NIL NIL \"BASE64\" 4096 NIL "
                + "(\"ATTACHMENT\" (\"FILENAME\" \"invoice.pdf\")) NIL NIL)";
        String jpgPart = "(\"IMAGE\" \"JPEG\" (\"NAME\" \"logo.jpg\") NIL NIL \"BASE64\" 512 NIL "
                + "(\"INLINE\" (\"FILENAME\" \"logo.jpg\")) NIL NIL)";
        String textPart = "(\"TEXT\" \"PLAIN\" (\"CHARSET\" \"UTF-8\") NIL NIL \"7BIT\" 20 1 NIL NIL NIL NIL)";
        return List.of(
                FakeImapServer.Mail.of(101, "10-Nov-2026 09:00:00 +0800",
                        "(NIL \"=?UTF-8?B?5Y+R56Wo?=\" "
                                + "((\"Invoice\" NIL \"billing\" \"meituan.com\")) NIL NIL NIL NIL NIL NIL NIL)",
                        "(" + textPart + pdfPart + jpgPart + " \"MIXED\" (\"BOUNDARY\" \"b1\") NIL NIL NIL)"),
                FakeImapServer.Mail.of(102, "11-Nov-2026 10:00:00 +0800",
                        "(NIL \"第二个\" NIL NIL NIL NIL NIL NIL NIL NIL)",
                        "(" + textPart + " \"MIXED\" (\"BOUNDARY\" \"b2\") NIL NIL NIL)"),
                FakeImapServer.Mail.of(103, "12-Nov-2026 11:00:00 +0800",
                        "(NIL \"第三个\" NIL NIL NIL NIL NIL NIL NIL NIL)",
                        "(" + textPart
                                + "(\"APPLICATION\" \"PDF\" (\"NAME\" \"statement.pdf\") NIL NIL \"BASE64\" 10 NIL "
                                + "(\"ATTACHMENT\" (\"FILENAME\" \"statement.pdf\")) NIL NIL)"
                                + " \"MIXED\" (\"BOUNDARY\" \"b3\") NIL NIL NIL)"));
    }

    private MailConnection connect() throws Exception {
        Properties props = new Properties();
        props.put("mail.store.protocol", "imap");
        props.put("mail.imap.host", "127.0.0.1");
        props.put("mail.imap.port", String.valueOf(server.port()));
        props.put("mail.imap.connectiontimeout", "3000");
        props.put("mail.imap.timeout", "5000");
        Session session = Session.getInstance(props);
        Store store = session.getStore("imap");
        store.connect("127.0.0.1", server.port(), "tester", "code");
        Folder inbox = store.getFolder(MailEndpoint.INBOX);
        inbox.open(Folder.READ_ONLY);
        return new JakartaMailConnection(store, inbox);
    }

    @Test
    @DisplayName("整箱扫描：一条 FETCH 取 3 封的头部，绝不发 BODY[]/RFC822")
    void scansAllWithoutFetchingBody() throws Exception {
        try (MailConnection connection = connect()) {
            HeaderScan scan = new JakartaMailboxReader(connection).readHeaders(ScanWindow.ALL, null, null);

            assertEquals(3, scan.scanned());
            assertEquals(3, scan.messages().size());
            assertFalse(scan.cancelled());

            MailMessage first = scan.messages().get(0);
            assertEquals(101L, first.uid());
            assertEquals("发票", first.subject());
            assertEquals(List.of("billing@meituan.com"), first.from());
            assertEquals("1:invoice.pdf", first.attachments().get(0).attachmentId());
            assertEquals("2:logo.jpg", first.attachments().get(1).attachmentId());
        }

        assertTrue(server.hasCommandMatching("FETCH 1:3 \\(UID INTERNALDATE ENVELOPE BODYSTRUCTURE\\)"),
                "应下发组合 FETCH，实际命令：" + server.commands());
        assertFalse(server.anyCommandContains("BODY[]"), "不能拉整封邮件");
        assertFalse(server.anyCommandContains("RFC822"), "不能拉整封邮件");
        assertFalse(server.anyCommandContains("BODY.PEEK"), "扫描阶段不取任何正文");
    }

    @Test
    @DisplayName("有日期范围：先 SEARCH SINCE/BEFORE（日粒度、已放宽），再 FETCH 候选集")
    void searchesBeforeFetching() throws Exception {
        long from = LocalDate.of(2026, 11, 10).atStartOfDay(ZoneId.systemDefault())
                .toInstant().toEpochMilli();
        long to = LocalDate.of(2026, 11, 30).atStartOfDay(ZoneId.systemDefault())
                .plusDays(1).minusNanos(1).toInstant().toEpochMilli();

        try (MailConnection connection = connect()) {
            HeaderScan scan = new JakartaMailboxReader(connection)
                    .readHeaders(ScanWindow.of(from, to), null, null);

            assertEquals(3, scan.scanned());
        }

        assertTrue(server.anyCommandContains("SEARCH SINCE 9-Nov-2026 BEFORE 2-Dec-2026"),
                "SEARCH 应放宽到 11-09 与 12-02，实际命令：" + server.commands());
        assertTrue(server.hasCommandMatching("FETCH 1:3"), "候选集应一次取完：" + server.commands());
    }

    @Test
    @DisplayName("候选集稀疏时按区间取，不会退化成整箱遍历")
    void sparseCandidatesUseRanges() throws Exception {
        server.setSearchResult("* SEARCH 1 3");

        long from = 1794240000000L;
        try (MailConnection connection = connect()) {
            HeaderScan scan = new JakartaMailboxReader(connection)
                    .readHeaders(ScanWindow.of(from, from + 86_400_000L), null, null);

            assertEquals(2, scan.scanned());
            assertEquals(List.of(101L, 103L), scan.messages().stream().map(MailMessage::uid).toList());
        }

        assertFalse(server.hasCommandMatching("FETCH 1:3 "), "不应把中间没命中的 2 号也取回来");
    }

    @Test
    @DisplayName("空收件箱：0 封，不发 FETCH")
    void emptyInbox() throws Exception {
        server.setMessages(List.of());

        try (MailConnection connection = connect()) {
            HeaderScan scan = new JakartaMailboxReader(connection).readHeaders(ScanWindow.ALL, null, null);
            assertEquals(0, scan.scanned());
            assertTrue(scan.messages().isEmpty());
        }

        assertFalse(server.anyCommandContains("FETCH"));
    }
}
