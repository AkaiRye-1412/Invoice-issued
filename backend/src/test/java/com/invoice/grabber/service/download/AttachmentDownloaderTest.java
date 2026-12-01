package com.invoice.grabber.service.download;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import com.invoice.grabber.common.BizException;
import com.invoice.grabber.common.ErrorCode;
import com.invoice.grabber.infra.mail.AttachmentFetchException;
import com.invoice.grabber.infra.mail.AttachmentFetcher;
import com.invoice.grabber.service.filter.PendingAttachment;
import com.invoice.grabber.service.parse.StubParsers;
import com.invoice.grabber.service.save.FileSaver;

/**
 * 下载编排的三条纪律：单条失败继续、连接失效中止、中止点在每个附件开始前。
 *
 * <p>用内存 fetcher，不连邮箱：这里要验的是"控制流"，不是 IMAP 协议
 * （协议部分由 {@code JakartaAttachmentFetcherTest} 用假服务器覆盖）。
 */
class AttachmentDownloaderTest {

    private static final long NOV_10 = LocalDate.of(2026, 11, 10).atStartOfDay(ZoneId.systemDefault())
            .toInstant().toEpochMilli();

    @TempDir
    Path root;

    private static PendingAttachment pending(long uid, String fileName) {
        return new PendingAttachment(uid, NOV_10, 1, "1:" + fileName, fileName, "application/pdf", 10);
    }

    /** 按 UID 给字节；可指定某些 UID 直接失败，或中途断开。 */
    private static final class FakeFetcher implements AttachmentFetcher {
        private final Map<Long, byte[]> contents = new HashMap<>();
        private final Map<Long, AttachmentFetchException.Kind> failures = new HashMap<>();
        private final List<Long> opened = new ArrayList<>();
        private boolean brokenStream;

        FakeFetcher with(long uid, String content) {
            contents.put(uid, content.getBytes(StandardCharsets.UTF_8));
            return this;
        }

        /** 二进制内容（PDF / zip 等，按 UTF-8 转字节会损坏）。 */
        FakeFetcher withBytes(long uid, byte[] content) {
            contents.put(uid, content);
            return this;
        }

        FakeFetcher failing(long uid, AttachmentFetchException.Kind kind) {
            failures.put(uid, kind);
            return this;
        }

        FakeFetcher withBrokenStream() {
            brokenStream = true;
            return this;
        }

        @Override
        public InputStream open(long mailUid, int attachmentIndex) throws AttachmentFetchException {
            opened.add(mailUid);
            AttachmentFetchException.Kind kind = failures.get(mailUid);
            if (kind != null) {
                throw new AttachmentFetchException(kind, "模拟失败：" + kind);
            }
            if (brokenStream) {
                return new InputStream() {
                    private int served;

                    @Override
                    public int read() throws IOException {
                        if (served++ < 4) {
                            return 'x';
                        }
                        throw new IOException("模拟传输中断");
                    }
                };
            }
            return new ByteArrayInputStream(contents.getOrDefault(mailUid, new byte[0]));
        }
    }

    @Test
    @DisplayName("全部成功：文件按清单落盘，结果逐条回调")
    void downloadsAll() throws Exception {
        FakeFetcher fetcher = new FakeFetcher().with(1, "PDF-1").with(2, "PDF-2");
        List<DownloadResult> results = new ArrayList<>();

        DownloadSummary summary = new AttachmentDownloader(fetcher, new FileSaver(), StubParsers.hit()).run(
                List.of(pending(1, "a.pdf"), pending(2, "b.pdf")), root, null, results::add);

        assertEquals(2, summary.ok());
        assertEquals(0, summary.failed());
        assertEquals(2, summary.processed());
        assertFalse(summary.cancelled());
        assertTrue(results.get(0).relativePath().startsWith("油票-"), "按类别-金额-日期命名");
        assertEquals(2, countFiles(root));
        assertTrue(anyFileContains(root, "PDF-1"));
        assertTrue(anyFileContains(root, "PDF-2"));
    }

    @Test
    @DisplayName("单个附件失败：记一条失败，继续下一个（R16）")
    void singleFailureDoesNotStopTheRest() throws Exception {
        FakeFetcher fetcher = new FakeFetcher()
                .with(1, "PDF-1")
                .failing(2, AttachmentFetchException.Kind.GONE)
                .with(3, "PDF-3");

        DownloadSummary summary = new AttachmentDownloader(fetcher, new FileSaver(), StubParsers.hit()).run(
                List.of(pending(1, "a.pdf"), pending(2, "b.pdf"), pending(3, "c.pdf")), root, null, null);

        assertEquals(2, summary.ok());
        assertEquals(1, summary.failed());
        assertEquals(3, summary.processed());
        assertEquals(2, countFiles(root), "失败之后的附件仍要继续下载，失败的附件不落盘");
    }

    @Test
    @DisplayName("单条读取中断（非连接失效）：记失败继续，不中止整轮")
    void brokenStreamIsSingleFailure() {
        FakeFetcher fetcher = new FakeFetcher().withBrokenStream();

        DownloadSummary summary = new AttachmentDownloader(fetcher, new FileSaver(), StubParsers.hit()).run(
                List.of(pending(1, "a.pdf"), pending(2, "b.pdf")), root, null, null);

        assertEquals(0, summary.ok());
        assertEquals(2, summary.failed(), "两条都应记失败，而不是整轮中止");
        assertEquals(2, summary.processed());
    }

    @Test
    @DisplayName("连接失效：抛 3002 让编排层中止本轮，不一个个重试")
    void connectionLostAborts() {
        FakeFetcher fetcher = new FakeFetcher().with(1, "PDF-1")
                .failing(2, AttachmentFetchException.Kind.CONNECTION_LOST);

        BizException e = assertThrows(BizException.class, () -> new AttachmentDownloader(fetcher, new FileSaver(), StubParsers.hit())
                .run(List.of(pending(1, "a.pdf"), pending(2, "b.pdf"), pending(3, "c.pdf")), root, null, null));

        assertEquals(ErrorCode.MAIL_UNREACHABLE, e.getCode());
        assertEquals(2, fetcher.opened.size(), "连接失效后不应再尝试第 3 个");
    }

    @Test
    @DisplayName("正文发票项：从正文链接拿到真 PDF 才落盘，按内容命名的类别-金额-日期")
    void bodyInvoiceSaved() throws Exception {
        // 用真实发票样本冒充"从正文链接下载到的 PDF"：换掉网络，只验下载层的编排
        byte[] invoiceBytes = resource("/invoices/oil.pdf");
        PendingAttachment item = PendingAttachment.bodyInvoice(77, NOV_10, "PDF发票下载 https://example.test/x");
        FakeFetcher fetcher = new FakeFetcher();

        DownloadSummary summary = new AttachmentDownloader(fetcher, new FileSaver(),
                new com.invoice.grabber.service.parse.InvoiceParser(), stubResolver(invoiceBytes)).run(
                        List.of(item), root, null, null);

        assertEquals(1, summary.ok());
        assertEquals(0, fetcher.opened.size(), "正文发票不应调用附件 fetcher");
        try (var files = Files.list(root)) {
            assertTrue(files.anyMatch(p -> p.getFileName().toString().startsWith("油票-415.00-")),
                    "应按发票内容命名");
        }
    }

    @Test
    @DisplayName("正文发票项：正文里拿不到真 PDF → 跳过，不生成自制 PDF(dev-806/274)")
    void bodyInvoiceWithoutPdfIsSkipped() throws Exception {
        PendingAttachment item = PendingAttachment.bodyInvoice(78, NOV_10,
                "尊敬的友商，您好！您的购货发票已添加至附件，请下载查收！");
        List<DownloadResult> results = new ArrayList<>();

        DownloadSummary summary = new AttachmentDownloader(new FakeFetcher(), new FileSaver(),
                new com.invoice.grabber.service.parse.InvoiceParser(), failingResolver()).run(
                        List.of(item), root, null, results::add);

        assertEquals(0, summary.ok());
        assertEquals(0, summary.failed(), "拿不到 PDF 不算失败，不该每轮重试计数");
        assertEquals(1, results.size());
        assertTrue(results.get(0).filtered(), "应记为过滤/跳过");

        assertEquals(0, countFiles(root), "不能落任何文件");
    }

    @Test
    @DisplayName("压缩包附件(dev-票根zip)：解出包内 PDF 再按内容命名落盘")
    void zipInvoiceExtracted() throws Exception {
        byte[] invoicePdf = resource("/invoices/oil.pdf");
        byte[] archive = zipOf("G1511370040_xml.xml", "<xml/>".getBytes(StandardCharsets.UTF_8),
                "G1511370040_ofd.ofd", "PK\u0003\u0004ofd".getBytes(StandardCharsets.ISO_8859_1),
                "G1511370040.pdf", invoicePdf);
        FakeFetcher fetcher = new FakeFetcher().withBytes(88, archive);
        PendingAttachment item = new PendingAttachment(88, NOV_10, 1, "1:苏E26L2A.zip",
                "苏E26L2A.zip", "application/octet-stream", archive.length);
        List<DownloadResult> results = new ArrayList<>();

        DownloadSummary summary = new AttachmentDownloader(fetcher, new FileSaver(),
                new com.invoice.grabber.service.parse.InvoiceParser()).run(
                        List.of(item), root, null, results::add);

        assertEquals(1, summary.ok(), "包里有真 PDF 就该保存");
        try (var files = Files.list(root)) {
            assertTrue(files.anyMatch(p -> p.getFileName().toString().startsWith("油票-415.00-")),
                    "应按包内发票内容命名：" + results.get(0).relativePath());
        }
    }

    @Test
    @DisplayName("压缩包里只有 OFD/XML：跳过，不落盘、不算失败")
    void zipWithoutPdfSkipped() throws Exception {
        byte[] archive = zipOf("a.xml", "<xml/>".getBytes(StandardCharsets.UTF_8),
                "a.ofd", "PK\u0003\u0004ofd".getBytes(StandardCharsets.ISO_8859_1));
        FakeFetcher fetcher = new FakeFetcher().withBytes(89, archive);
        PendingAttachment item = new PendingAttachment(89, NOV_10, 1, "1:only-ofd.zip",
                "only-ofd.zip", "application/zip", archive.length);
        List<DownloadResult> results = new ArrayList<>();

        DownloadSummary summary = new AttachmentDownloader(fetcher, new FileSaver(),
                new com.invoice.grabber.service.parse.InvoiceParser()).run(
                        List.of(item), root, null, results::add);

        assertEquals(0, summary.ok());
        assertEquals(0, summary.failed());
        assertTrue(results.get(0).filtered(), "应记为过滤/跳过");
        assertEquals(0, countFiles(root));
    }

    /** 按「文件名, 内容」成对组装一个 zip。 */
    private static byte[] zipOf(Object... nameAndBytes) throws IOException {
        java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream();
        try (java.util.zip.ZipOutputStream zos = new java.util.zip.ZipOutputStream(out)) {
            for (int i = 0; i < nameAndBytes.length; i += 2) {
                zos.putNextEntry(new java.util.zip.ZipEntry((String) nameAndBytes[i]));
                zos.write((byte[]) nameAndBytes[i + 1]);
                zos.closeEntry();
            }
        }
        return out.toByteArray();
    }

    /** 冒充"从正文链接下载到了真 PDF"。 */    private static com.invoice.grabber.service.parse.InvoiceBodyResolver stubResolver(byte[] pdf) {
        return new com.invoice.grabber.service.parse.InvoiceBodyResolver() {
            @Override
            public byte[] resolve(String bodyText) {
                return pdf;
            }
        };
    }

    /** 冒充"正文里所有链接都不是 PDF"。 */
    private static com.invoice.grabber.service.parse.InvoiceBodyResolver failingResolver() {
        return new com.invoice.grabber.service.parse.InvoiceBodyResolver() {
            @Override
            public byte[] resolve(String bodyText) throws IOException {
                throw new IOException("正文里没有发票 PDF 下载链接");
            }
        };
    }

    private byte[] resource(String path) throws IOException {
        try (InputStream in = getClass().getResourceAsStream(path)) {
            assertTrue(in != null, "测试资源缺失：" + path);
            return in.readAllBytes();
        }
    }

    @Test
    @DisplayName("中止检查点在每个附件开始前：正在传的不打断，未处理的不计失败")
    void cancelStopsBeforeNextAttachment() {
        FakeFetcher fetcher = new FakeFetcher().with(1, "PDF-1").with(2, "PDF-2");
        AtomicInteger checks = new AtomicInteger();

        DownloadSummary summary = new AttachmentDownloader(fetcher, new FileSaver(), StubParsers.hit()).run(
                List.of(pending(1, "a.pdf"), pending(2, "b.pdf")), root, () -> checks.incrementAndGet() > 1, null);

        assertEquals(1, summary.processed());
        assertEquals(0, summary.failed(), "未处理的不算失败（R22）");
        assertTrue(summary.cancelled());
        assertEquals(List.of(1L), fetcher.opened);
    }

    @Test
    @DisplayName("发票号码去重：两封不同邮件同一张发票，只落一份(dev-同号)")
    void sameInvoiceNoSavedOnce() throws Exception {
        // 字节不同 → 不会被"同名同大小"挡住，必然走到号码去重分支
        FakeFetcher fetcher = new FakeFetcher().with(1, "PDF-A 内容").with(2, "PDF-B 内容");
        List<DownloadResult> results = new ArrayList<>();

        DownloadSummary summary = new AttachmentDownloader(fetcher, new FileSaver(),
                StubParsers.withInvoiceNo("26117000001494765678")).run(
                        List.of(pending(1, "a.pdf"), pending(2, "b.pdf")), root, null, results::add);

        assertEquals(1, summary.ok(), "只应真正落一份");
        assertEquals(1, summary.duplicate(), "第二份按号码重复跳过");
        assertEquals(1, countFiles(root), "盘上只能有一个文件");
        assertEquals("26117000001494765678", results.get(1).invoiceNo());
        assertTrue(results.get(1).reason() != null && results.get(1).reason().contains("已抓取"),
                "跳过原因要说明是号码重复：" + results.get(1).reason());
    }

    @Test
    @DisplayName("发票号码去重：历史已抓过的号码，本轮直接跳过不落盘")
    void skipsKnownInvoiceNo() throws Exception {
        FakeFetcher fetcher = new FakeFetcher().with(1, "PDF-NEW");
        Map<String, String> known = Map.of("26117000001494765678", "油票-100.00-2026-11-1.pdf");
        List<DownloadResult> results = new ArrayList<>();

        DownloadSummary summary = new AttachmentDownloader(fetcher, new FileSaver(),
                StubParsers.withInvoiceNo("26117000001494765678")).run(
                        List.of(pending(1, "a.pdf")), root, null, results::add, known);

        assertEquals(0, summary.ok());
        assertEquals(1, summary.duplicate());
        assertEquals(0, countFiles(root), "已知号码不应再落盘");
        assertEquals("油票-100.00-2026-11-1.pdf", results.get(0).relativePath(),
                "要把已有文件路径回传，编排层才能写记录");
    }

    private static long countFiles(Path dir) throws IOException {
        try (var files = Files.list(dir)) {
            return files.count();
        }
    }

    private static boolean anyFileContains(Path dir, String text) throws IOException {
        try (var files = Files.list(dir)) {
            for (Path f : files.toList()) {
                if (Files.readString(f).contains(text)) {
                    return true;
                }
            }
        }
        return false;
    }
}
