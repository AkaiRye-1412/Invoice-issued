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

        DownloadSummary summary = new AttachmentDownloader(fetcher, new FileSaver()).run(
                List.of(pending(1, "a.pdf"), pending(2, "b.pdf")), root, null, results::add);

        assertEquals(2, summary.ok());
        assertEquals(0, summary.failed());
        assertEquals(2, summary.processed());
        assertFalse(summary.cancelled());
        assertEquals("2026/11/a.pdf", results.get(0).relativePath());
        assertEquals("PDF-1", Files.readString(root.resolve("2026/11/a.pdf")));
        assertEquals("PDF-2", Files.readString(root.resolve("2026/11/b.pdf")));
    }

    @Test
    @DisplayName("单个附件失败：记一条失败，继续下一个（R16）")
    void singleFailureDoesNotStopTheRest() throws Exception {
        FakeFetcher fetcher = new FakeFetcher()
                .with(1, "PDF-1")
                .failing(2, AttachmentFetchException.Kind.GONE)
                .with(3, "PDF-3");

        DownloadSummary summary = new AttachmentDownloader(fetcher, new FileSaver()).run(
                List.of(pending(1, "a.pdf"), pending(2, "b.pdf"), pending(3, "c.pdf")), root, null, null);

        assertEquals(2, summary.ok());
        assertEquals(1, summary.failed());
        assertEquals(3, summary.processed());
        assertTrue(Files.exists(root.resolve("2026/11/c.pdf")), "失败之后的附件仍要继续下载");
        assertFalse(Files.exists(root.resolve("2026/11/b.pdf")), "失败的附件不落盘，也不写记录");
    }

    @Test
    @DisplayName("单条读取中断（非连接失效）：记失败继续，不中止整轮")
    void brokenStreamIsSingleFailure() {
        FakeFetcher fetcher = new FakeFetcher().withBrokenStream();

        DownloadSummary summary = new AttachmentDownloader(fetcher, new FileSaver()).run(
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

        BizException e = assertThrows(BizException.class, () -> new AttachmentDownloader(fetcher, new FileSaver())
                .run(List.of(pending(1, "a.pdf"), pending(2, "b.pdf"), pending(3, "c.pdf")), root, null, null));

        assertEquals(ErrorCode.MAIL_UNREACHABLE, e.getCode());
        assertEquals(2, fetcher.opened.size(), "连接失效后不应再尝试第 3 个");
    }

    @Test
    @DisplayName("中止检查点在每个附件开始前：正在传的不打断，未处理的不计失败")
    void cancelStopsBeforeNextAttachment() {
        FakeFetcher fetcher = new FakeFetcher().with(1, "PDF-1").with(2, "PDF-2");
        AtomicInteger checks = new AtomicInteger();

        DownloadSummary summary = new AttachmentDownloader(fetcher, new FileSaver()).run(
                List.of(pending(1, "a.pdf"), pending(2, "b.pdf")), root, () -> checks.incrementAndGet() > 1, null);

        assertEquals(1, summary.processed());
        assertEquals(0, summary.failed(), "未处理的不算失败（R22）");
        assertTrue(summary.cancelled());
        assertEquals(List.of(1L), fetcher.opened);
    }
}
