package com.invoice.grabber.service.download;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Properties;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import com.invoice.grabber.infra.mail.FakeImapServer;
import com.invoice.grabber.infra.mail.JakartaAttachmentFetcher;
import com.invoice.grabber.infra.mail.JakartaMailConnection;
import com.invoice.grabber.infra.mail.JakartaMailboxReader;
import com.invoice.grabber.infra.mail.MailConnection;
import com.invoice.grabber.infra.mail.MailEndpoint;
import com.invoice.grabber.service.filter.FilterCriteria;
import com.invoice.grabber.service.filter.MailScanner;
import com.invoice.grabber.service.filter.PendingAttachment;
import com.invoice.grabber.service.filter.ScanResult;
import com.invoice.grabber.service.parse.StubParsers;
import com.invoice.grabber.service.save.FileSaver;

import jakarta.mail.Folder;
import jakarta.mail.Session;
import jakarta.mail.Store;

/**
 * M3 扫描 → M4 下载 → M5 落盘的接缝测试（不连真实邮箱、不查数据库）。
 *
 * <p>这条链最容易出的错是<b>序号错位</b>：扫描说"第 2 个附件是 statement.pdf"，
 * 下载却按第 2 个 MIME 段去取，结果把中间的 zip 存成了发票。所以第二封邮件故意放
 * {@code 正文 / zip / pdf} 三段——PDF 是第 2 个附件，但落在第 3 段：
 * 只有两处口径真的同源，文件内容才对得上。
 */
class GrabPipelineTest {

    private static final byte[] INVOICE = "%PDF-1.7 invoice".getBytes(StandardCharsets.UTF_8);
    private static final byte[] STATEMENT = "%PDF-1.7 statement".getBytes(StandardCharsets.UTF_8);
    private static final byte[] ZIP = {0x50, 0x4B, 0x03, 0x04, 0x00, 0x01};

    private FakeImapServer server;
    private MailConnection connection;

    @TempDir
    Path root;

    @BeforeEach
    void setUp() throws Exception {
        server = new FakeImapServer();
        server.start();
        server.setMessages(List.of(invoiceMail(), statementMail()));
        connection = connect();
    }

    @AfterEach
    void tearDown() {
        if (connection != null) {
            connection.close();
        }
        server.close();
    }

    @Test
    @DisplayName("扫描出的附件序号与下载取到的 MIME 段一致，落盘内容正确")
    void scanThenDownloadKeepsAttachmentIdentity() throws Exception {
        ScanResult scan = new MailScanner().scan(new JakartaMailboxReader(connection),
                FilterCriteria.of(List.of("billing@meituan.com"), List.of("发票"), null, null), null, null);

        assertEquals(2, scan.matched());
        assertEquals(3, scan.attachments().size(), "第二封的 zip 也进清单（包内可能是发票 PDF）");
        List<String> ids = scan.attachments().stream().map(PendingAttachment::attachmentId).toList();
        assertEquals(List.of("1:发票.pdf", "1:归档.zip", "2:statement.pdf"), ids);

        DownloadSummary summary = new AttachmentDownloader(
                new JakartaAttachmentFetcher(connection), new FileSaver(), StubParsers.hit())
                .run(scan.attachments(), root, null, null);

        assertEquals(2, summary.ok());
        assertEquals(0, summary.failed());
        assertEquals(3, summary.processed(), "假 zip 也算处理过（包内没 PDF → 过滤，不计失败）");

        // 新抓取模式：按「类别-金额-接收日期」命名（日期取 INTERNALDATE，不补零）
        assertArrayEquals(INVOICE, readNamed(root, "油票-", INVOICE));
        assertArrayEquals(STATEMENT, readNamed(root, "油票-", STATEMENT));

        // 第一封的 PDF 在第 2 段；第二封的 PDF 在第 3 段（第 2 段是 zip）
        assertTrue(server.hasCommandMatching("BODY\\.PEEK\\[2\\]"), "实际命令：" + server.commands());
        assertTrue(server.hasCommandMatching("BODY\\.PEEK\\[3\\]"), "实际命令：" + server.commands());
        assertFalse(server.anyCommandContains("BODY[]"), "任何阶段都不该拉整封邮件");
        assertFalse(server.hasCommandMatching("BODY\\.PEEK\\[1\\]"), "正文段不该被取");
    }

    /** 按前缀 + 期望内容找文件（新命名金额随内容哈希，故不写死金额）。 */
    private static byte[] readNamed(Path dir, String prefix, byte[] expected) throws IOException {
        try (var files = Files.list(dir)) {
            for (Path f : files.toList()) {
                byte[] bytes = Files.readAllBytes(f);
                if (f.getFileName().toString().startsWith(prefix) && java.util.Arrays.equals(bytes, expected)) {
                    return bytes;
                }
            }
        }
        throw new AssertionError("未找到前缀为 " + prefix + " 且内容匹配的文件");
    }

    // ------------------------------------------------------------------ 夹具

    private static FakeImapServer.Mail invoiceMail() {
        byte[] pdf = Base64.getEncoder().encode(INVOICE);
        byte[] text = "您的电子发票".getBytes(StandardCharsets.UTF_8);
        Map<String, byte[]> sections = new LinkedHashMap<>();
        sections.put("1", text);
        sections.put("2", pdf);

        String bodyStructure = "("
                + "(\"TEXT\" \"PLAIN\" (\"CHARSET\" \"UTF-8\") NIL NIL \"7BIT\" " + text.length + " 1 NIL NIL NIL NIL)"
                + "(\"APPLICATION\" \"PDF\" (\"NAME\" \"=?UTF-8?B?5Y+R56WoLnBkZg==?=\") NIL NIL \"BASE64\" " + pdf.length
                + " NIL (\"ATTACHMENT\" (\"FILENAME\" \"=?UTF-8?B?5Y+R56WoLnBkZg==?=\")) NIL NIL)"
                + " \"MIXED\" (\"BOUNDARY\" \"m1\") NIL NIL NIL)";

        return new FakeImapServer.Mail(201, "10-Nov-2026 09:00:00 +0800",
                "(NIL \"=?UTF-8?B?5Y+R56Wo?=\" ((\"Billing\" NIL \"billing\" \"meituan.com\")) NIL NIL NIL NIL NIL NIL NIL)",
                bodyStructure, sections);
    }

    /** 正文 / zip / pdf：PDF 是第 2 个附件，却落在第 3 个 MIME 段。 */
    private static FakeImapServer.Mail statementMail() {
        byte[] pdf = Base64.getEncoder().encode(STATEMENT);
        byte[] zip = Base64.getEncoder().encode(ZIP);
        byte[] text = "对账单见附件".getBytes(StandardCharsets.UTF_8);
        Map<String, byte[]> sections = new LinkedHashMap<>();
        sections.put("1", text);
        sections.put("2", zip);
        sections.put("3", pdf);

        String bodyStructure = "("
                + "(\"TEXT\" \"PLAIN\" (\"CHARSET\" \"UTF-8\") NIL NIL \"7BIT\" " + text.length + " 1 NIL NIL NIL NIL)"
                + "(\"APPLICATION\" \"ZIP\" (\"NAME\" \"=?UTF-8?B?5b2S5qGjLnppcA==?=\") NIL NIL \"BASE64\" " + zip.length
                + " NIL (\"ATTACHMENT\" (\"FILENAME\" \"=?UTF-8?B?5b2S5qGjLnppcA==?=\")) NIL NIL)"
                + "(\"APPLICATION\" \"PDF\" (\"NAME\" \"statement.pdf\") NIL NIL \"BASE64\" " + pdf.length
                + " NIL (\"ATTACHMENT\" (\"FILENAME\" \"statement.pdf\")) NIL NIL)"
                + " \"MIXED\" (\"BOUNDARY\" \"m2\") NIL NIL NIL)";

        return new FakeImapServer.Mail(202, "12-Nov-2026 15:30:00 +0800",
                "(NIL \"=?UTF-8?B?5Y+R56Wo5a+56LSm5Y2V?=\" ((\"Billing\" NIL \"billing\" \"meituan.com\")) NIL NIL NIL NIL NIL NIL NIL)",
                bodyStructure, sections);
    }

    private MailConnection connect() throws Exception {
        Properties props = new Properties();
        props.put("mail.store.protocol", "imap");
        props.put("mail.imap.host", "127.0.0.1");
        props.put("mail.imap.port", String.valueOf(server.port()));
        props.put("mail.imap.connectiontimeout", "3000");
        props.put("mail.imap.timeout", "5000");
        props.put("mail.imap.partialfetch", "true");
        props.put("mail.imap.peek", "true");
        props.put("mail.imap.fetchsize", "16384");
        Session session = Session.getInstance(props);
        Store store = session.getStore("imap");
        store.connect("127.0.0.1", server.port(), "tester", "code");
        Folder inbox = store.getFolder(MailEndpoint.INBOX);
        inbox.open(Folder.READ_ONLY);
        return new JakartaMailConnection(store, inbox);
    }

}
