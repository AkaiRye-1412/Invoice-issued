package com.invoice.grabber.service.orchestrator;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Base64;
import java.util.HashMap;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import com.invoice.grabber.infra.mail.FakeImapServer;
import com.invoice.grabber.infra.mail.JakartaMailConnection;
import com.invoice.grabber.infra.mail.MailConnection;
import com.invoice.grabber.infra.mail.MailConnector;
import com.invoice.grabber.infra.mail.MailCredentials;
import com.invoice.grabber.infra.mail.MailEndpoint;
import com.invoice.grabber.infra.mail.MailErrors;
import com.invoice.grabber.service.config.GrabSettings;
import com.invoice.grabber.service.filter.FilterCriteria;

import jakarta.mail.Folder;
import jakarta.mail.Session;
import jakarta.mail.Store;

/**
 * M6 编排链路的单测：预检 → 连接 → 扫描 → 去重 → 下载 → 写记录。
 *
 * <p>用假 IMAP 服务器跑真实协议、用内存记录库代替 SQLite，因此每条用例都能验证
 * "这一刻到底发了什么命令、写了哪些记录、计数与终局怎么变"。
 * 真正需要数据库的部分由 {@link MybatisGrabRecordStoreTest} 覆盖。
 */
class GrabRunnerTest {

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
        server.close();
    }

    // ------------------------------------------------------------- 主流程

    @Test
    @DisplayName("两个 PDF 全部落盘并按附件逐条写记录")
    void downloadsEverythingAndWritesRecords() throws Exception {
        MemoryStore store = new MemoryStore();
        RecordingListener listener = new RecordingListener();

        GrabResult result = runner(okConnector(), store).run(settings(root.toString()), null, listener);

        assertEquals(RunOutcome.COMPLETED, result.outcome());
        assertEquals(2, result.ok());
        assertEquals(0, result.fail());
        assertEquals(0, result.skip());
        assertEquals(2, result.total());
        assertEquals(2, result.processed());

        assertArrayEquals(INVOICE, Files.readAllBytes(root.resolve("2026/11/发票.pdf")));
        assertArrayEquals(STATEMENT, Files.readAllBytes(root.resolve("2026/11/statement.pdf")));

        assertEquals(2, store.saved.size());
        GrabRecord first = store.saved.get(0);
        assertEquals(root.toString(), first.saveDir());
        assertEquals(MailEndpoint.INBOX, first.folder());
        assertEquals(201L, first.mailUid());
        assertEquals("1:发票.pdf", first.attachmentId());
        assertEquals("发票.pdf", first.fileName());
        assertEquals("2026/11/发票.pdf", first.filePath());
        assertTrue(first.fileSize() > 0);

        assertEquals(List.of("PRECHECK", "CONNECTING", "SCANNING", "DOWNLOADING"), listener.stages);
        GrabCounters last = listener.counters.get(listener.counters.size() - 1);
        assertEquals(new GrabCounters(2, 2, 2, 0, 0), last);
    }

    @Test
    @DisplayName("已有记录且文件还在 → 计入跳过，且不会再取它的字节")
    void skipsAlreadyGrabbedAttachments() throws Exception {
        MemoryStore store = new MemoryStore();
        store.put(root.toString(), MailEndpoint.INBOX, 201L, "1:发票.pdf");
        // 记录对应的文件必须真的存在，否则会按"文件已不在"重抓（见下一条用例）
        Files.createDirectories(root.resolve("2026/11"));
        Files.writeString(root.resolve("2026/11/发票.pdf"), "旧内容");

        GrabResult result = runner(okConnector(), store).run(settings(root.toString()), null, null);

        assertEquals(RunOutcome.COMPLETED, result.outcome());
        assertEquals(1, result.ok());
        assertEquals(1, result.skip());
        assertEquals(2, result.total());
        assertEquals(2, result.processed());
        assertEquals("旧内容", Files.readString(root.resolve("2026/11/发票.pdf")), "跳过的不该被覆盖");
        assertTrue(Files.exists(root.resolve("2026/11/statement.pdf")));
        assertFalse(server.hasCommandMatching("UID FETCH 201 "), "跳过项不该再取字节：" + server.commands());
    }

    @Test
    @DisplayName("有记录但文件已被删 → 重新下载，并覆盖原记录")
    void missingFileIsDownloadedAgain() throws Exception {
        MemoryStore store = new MemoryStore();
        store.put(root.toString(), MailEndpoint.INBOX, 201L, "1:发票.pdf");
        // 只留记录、不建文件：模拟用户清空了保存目录
        RecordingListener listener = new RecordingListener();

        GrabResult result = runner(okConnector(), store).run(settings(root.toString()), null, listener);

        assertEquals(RunOutcome.COMPLETED, result.outcome());
        assertEquals(2, result.ok(), "两个附件都应重下");
        assertEquals(0, result.skip(), "记录在但文件不在，不能算跳过");
        assertArrayEquals(INVOICE, Files.readAllBytes(root.resolve("2026/11/发票.pdf")));
        assertTrue(listener.logs.stream().anyMatch(t -> t.startsWith("[重抓]")), listener.logs.toString());

        assertEquals(2, store.saved.size(), "重抓后记录被覆盖，不应撞唯一索引也不应多出一条");
        assertEquals(1, store.countFor(201L, "1:发票.pdf"));
    }

    @Test
    @DisplayName("同一张发票被两封邮件重复投递：只落一份，第二封计跳过并写记录")
    void duplicateContentIsSkippedInsteadOfCopied() throws Exception {
        // uid 不同、附件名与字节完全相同（12306 会把同一份 PDF 发两遍）
        server.setMessages(List.of(invoiceMail(201L), invoiceMail(203L)));
        MemoryStore store = new MemoryStore();
        RecordingListener listener = new RecordingListener();

        GrabResult result = runner(okConnector(), store).run(settings(root.toString()), null, listener);

        assertEquals(RunOutcome.COMPLETED, result.outcome());
        assertEquals(1, result.ok(), "只应真正写一份");
        assertEquals(1, result.skip(), "重复投递的那封计入跳过");
        assertEquals(0, result.fail());
        assertEquals(2, result.total());
        assertEquals(2, result.processed());

        try (var files = Files.list(root.resolve("2026/11"))) {
            assertEquals(List.of("发票.pdf"), files.map(p -> p.getFileName().toString()).sorted().toList(),
                    "不该出现 发票(1).pdf");
        }
        assertEquals(2, store.saved.size(), "重复的那条也要写记录，否则下轮又下一遍");
        assertTrue(listener.logs.stream().anyMatch(t -> t.startsWith("[跳过]") && t.contains("内容重复")),
                listener.logs.toString());
    }

    @Test
    @DisplayName("同名但内容不同（大小不同）仍然各存一份")
    void sameNameDifferentContentIsKeptSeparately() throws Exception {
        // 名字相同、字节数不同：不是同一份内容，必须各存一份（发票(1).pdf）
        server.setMessages(List.of(invoiceMail(201L, INVOICE),
                invoiceMail(204L, "%PDF-1.7 another invoice".getBytes(StandardCharsets.UTF_8))));

        GrabResult result = runner(okConnector(), new MemoryStore())
                .run(settings(root.toString()), null, null);

        assertEquals(2, result.ok());
        assertEquals(0, result.skip());
        assertTrue(Files.exists(root.resolve("2026/11/发票.pdf")));
        assertTrue(Files.exists(root.resolve("2026/11/发票(1).pdf")));
    }

    @Test
    @DisplayName("一封都不匹配时正常结束，不算失败")
    void emptyResultIsCompleted() {
        RecordingListener listener = new RecordingListener();
        GrabSettings settings = new GrabSettings(credentials(),
                FilterCriteria.of(List.of("someone@else.com"), List.of("发票"), null, null),
                root.toString());

        GrabResult result = runner(okConnector(), new MemoryStore()).run(settings, null, listener);

        assertEquals(RunOutcome.COMPLETED, result.outcome());
        assertEquals(0, result.ok());
        assertEquals(0, result.total());
        assertTrue(listener.logs.stream().anyMatch(t -> t.startsWith("[结果]")), listener.logs.toString());
    }

    // --------------------------------------------------------------- 中止

    @Test
    @DisplayName("保存目录不存在 → 预检失败，根本不去连邮箱")
    void precheckFailStopsBeforeConnecting() {
        AtomicInteger connects = new AtomicInteger();
        MailConnector connector = creds -> {
            connects.incrementAndGet();
            return connection;
        };
        String missing = root.resolve("not-exists").toString();

        GrabResult result = new GrabRunner(connector, new MemoryStore()).run(settings(missing), null, null);

        assertEquals(RunOutcome.PRECHECK_FAIL, result.outcome());
        assertEquals(0, connects.get());
        assertTrue(result.message().contains("保存目录不可用"), result.message());
        assertEquals(0, result.total());
    }

    @Test
    @DisplayName("保存目录为空 → 预检失败并给出可操作提示")
    void blankSaveDirFailsPrecheck() {
        GrabResult result = runner(okConnector(), new MemoryStore()).run(settings("  "), null, null);

        assertEquals(RunOutcome.PRECHECK_FAIL, result.outcome());
        assertTrue(result.message().contains("未设置"), result.message());
    }

    @Test
    @DisplayName("连接失败 → 中止为连接中断，计数为零")
    void connectFailureAborts() {
        MailConnector connector = creds -> {
            throw MailErrors.unreachable(new IOException("boom"));
        };

        GrabResult result = new GrabRunner(connector, new MemoryStore()).run(settings(root.toString()), null, null);

        assertEquals(RunOutcome.DISCONNECTED, result.outcome());
        assertEquals(0, result.ok());
        assertTrue(result.message().contains("无法连接邮箱服务器"), result.message());
    }

    @Test
    @DisplayName("进入扫描前用户已点停止 → 手动停止，不产生计数")
    void stopBeforeScanning() {
        AtomicBoolean stop = new AtomicBoolean();
        GrabListener listener = new RecordingListener() {
            @Override
            public void onStage(GrabState stage) {
                super.onStage(stage);
                if (stage == GrabState.SCANNING) {
                    stop.set(true);
                }
            }
        };

        GrabResult result = runner(okConnector(), new MemoryStore())
                .run(settings(root.toString()), stop::get, listener);

        assertEquals(RunOutcome.USER_STOPPED, result.outcome());
        assertEquals(0, result.total());
    }

    @Test
    @DisplayName("下载中途停止：已完成的保留，未处理的不计失败")
    void stopDuringDownloadKeepsFinished() throws Exception {
        AtomicBoolean stop = new AtomicBoolean();
        GrabListener listener = new RecordingListener() {
            @Override
            public void onLog(String level, String text) {
                super.onLog(level, text);
                if (text.startsWith("[成功]")) {
                    stop.set(true);
                }
            }
        };

        GrabResult result = runner(okConnector(), new MemoryStore())
                .run(settings(root.toString()), stop::get, listener);

        assertEquals(RunOutcome.USER_STOPPED, result.outcome());
        assertEquals(1, result.ok());
        assertEquals(0, result.fail());
        assertEquals(2, result.total());
        assertEquals(1, result.processed());
        assertTrue(Files.exists(root.resolve("2026/11/发票.pdf")));
        assertFalse(Files.exists(root.resolve("2026/11/statement.pdf")));
    }

    // ------------------------------------------------------------- 降级

    @Test
    @DisplayName("记录写不进去时文件仍算成功，但留一条警告")
    void recordSaveFailureIsWarnOnly() {
        MemoryStore store = new MemoryStore();
        store.failOnSave = true;
        RecordingListener listener = new RecordingListener();

        GrabResult result = runner(okConnector(), store).run(settings(root.toString()), null, listener);

        assertEquals(RunOutcome.COMPLETED, result.outcome());
        assertEquals(2, result.ok());
        assertEquals(0, result.fail());
        assertTrue(listener.logs.stream().anyMatch(t -> t.contains("[警告]") && t.contains("重复下载")),
                listener.logs.toString());
    }

    @Test
    @DisplayName("去重查询失败时不盲目下载，按中止处理")
    void storeReadFailureAborts() {
        GrabRecordStore broken = new MemoryStore() {
            @Override
            public Map<String, String> grabbedFiles(String saveDir, String folder) {
                throw new IllegalStateException("database is locked");
            }
        };

        GrabResult result = runner(okConnector(), broken).run(settings(root.toString()), null, null);

        assertEquals(RunOutcome.DISCONNECTED, result.outcome());
        assertEquals(0, result.ok());
        assertTrue(result.message().contains("读取本地抓取记录失败"), result.message());
    }

    // -------------------------------------------------------------- 辅助

    private MailConnector okConnector() {
        return creds -> connection;
    }

    private GrabRunner runner(MailConnector connector, GrabRecordStore store) {
        return new GrabRunner(connector, store);
    }

    private static MailCredentials credentials() {
        return new MailCredentials("tester@qq.com", "code");
    }

    private GrabSettings settings(String saveDir) {
        return new GrabSettings(credentials(),
                FilterCriteria.of(List.of("billing@meituan.com"), List.of("发票"), null, null), saveDir);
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

    private static FakeImapServer.Mail invoiceMail() {
        return invoiceMail(201L, INVOICE);
    }

    private static FakeImapServer.Mail invoiceMail(long uid) {
        return invoiceMail(uid, INVOICE);
    }

    /** 一封带单个 PDF 附件的发票邮件；{@code pdfBytes} 不同即"同名但内容不同"的场景。 */
    private static FakeImapServer.Mail invoiceMail(long uid, byte[] pdfBytes) {
        byte[] pdf = Base64.getEncoder().encode(pdfBytes);
        byte[] text = "您的电子发票".getBytes(StandardCharsets.UTF_8);
        Map<String, byte[]> sections = new LinkedHashMap<>();
        sections.put("1", text);
        sections.put("2", pdf);

        String bodyStructure = "("
                + "(\"TEXT\" \"PLAIN\" (\"CHARSET\" \"UTF-8\") NIL NIL \"7BIT\" " + text.length + " 1 NIL NIL NIL NIL)"
                + "(\"APPLICATION\" \"PDF\" (\"NAME\" \"=?UTF-8?B?5Y+R56WoLnBkZg==?=\") NIL NIL \"BASE64\" " + pdf.length
                + " NIL (\"ATTACHMENT\" (\"FILENAME\" \"=?UTF-8?B?5Y+R56WoLnBkZg==?=\")) NIL NIL)"
                + " \"MIXED\" (\"BOUNDARY\" \"m1\") NIL NIL NIL)";

        return new FakeImapServer.Mail(uid, "10-Nov-2026 09:00:00 +0800",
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

    // -------------------------------------------------------------- 替身

    private static class MemoryStore implements GrabRecordStore {

        /** 去重键 → 相对路径（与真实实现同语义：记录带路径，编排层再判文件在不在）。 */
        private final Map<String, String> byScope = new HashMap<>();
        final List<GrabRecord> saved = new ArrayList<>();
        boolean failOnSave;

        /** 直接塞一条"已抓过"的记录；路径按 03 §3.2 的 {@code 年/月/文件名} 约定生成。 */
        void put(String saveDir, String folder, long mailUid, String attachmentId) {
            String fileName = attachmentId.substring(attachmentId.indexOf(':') + 1);
            byScope.put(key(saveDir, folder, mailUid, attachmentId), "2026/11/" + fileName);
        }

        int countFor(long mailUid, String attachmentId) {
            int count = 0;
            for (GrabRecord r : saved) {
                if (r.mailUid() == mailUid && r.attachmentId().equals(attachmentId)) {
                    count++;
                }
            }
            return count;
        }

        @Override
        public Map<String, String> grabbedFiles(String saveDir, String folder) {
            Map<String, String> files = new HashMap<>();
            String prefix = scope(saveDir, folder);
            byScope.forEach((k, v) -> {
                if (k.startsWith(prefix)) {
                    files.put(k.substring(prefix.length()), v);
                }
            });
            return files;
        }

        @Override
        public void save(GrabRecord record) {
            if (failOnSave) {
                throw new IllegalStateException("模拟写库失败");
            }
            // 覆盖语义：先移掉同键的旧记录，再追加（对应真实实现的 delete + insert）
            saved.removeIf(r -> r.saveDir().equals(record.saveDir())
                    && r.folder().equals(record.folder())
                    && r.mailUid() == record.mailUid()
                    && r.attachmentId().equals(record.attachmentId()));
            saved.add(record);
            byScope.put(key(record.saveDir(), record.folder(), record.mailUid(), record.attachmentId()),
                    record.filePath());
        }

        private static String key(String saveDir, String folder, long mailUid, String attachmentId) {
            return scope(saveDir, folder) + GrabRecordStore.keyOf(mailUid, attachmentId);
        }

        private static String scope(String saveDir, String folder) {
            return saveDir + "|" + folder + "|";
        }
    }

    private static class RecordingListener implements GrabListener {

        final List<String> stages = new ArrayList<>();
        final List<GrabCounters> counters = new ArrayList<>();
        final List<String> logs = new ArrayList<>();

        @Override
        public void onStage(GrabState stage) {
            stages.add(stage.name());
        }

        @Override
        public void onProgress(GrabCounters snapshot) {
            counters.add(snapshot);
        }

        @Override
        public void onLog(String level, String text) {
            logs.add(text);
        }
    }
}
