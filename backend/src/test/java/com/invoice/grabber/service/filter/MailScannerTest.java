package com.invoice.grabber.service.filter;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;
import java.util.function.BooleanSupplier;
import java.util.function.IntConsumer;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import com.invoice.grabber.infra.mail.HeaderScan;
import com.invoice.grabber.infra.mail.MailAttachment;
import com.invoice.grabber.infra.mail.MailMessage;
import com.invoice.grabber.infra.mail.MailboxReader;
import com.invoice.grabber.infra.mail.ScanWindow;

/**
 * 用内存邮箱验证"读头部 → 判条件 → 出待下载清单"的接缝，不连真实 IMAP。
 */
class MailScannerTest {

    private static final long NOV_10 = 1794240000000L; // 2026-11-10 00:00:00 +0800

    /** 只回固定数据的内存邮箱，同时记下调用参数供断言。 */
    private static final class FakeReader implements MailboxReader {
        private final List<MailMessage> messages;
        private final boolean cancelled;
        private ScanWindow window;
        private int progressCalls;

        FakeReader(List<MailMessage> messages, boolean cancelled) {
            this.messages = messages;
            this.cancelled = cancelled;
        }

        @Override
        public HeaderScan readHeaders(ScanWindow window, BooleanSupplier stop, IntConsumer scanned) {
            this.window = window;
            if (scanned != null) {
                scanned.accept(messages.size());
                progressCalls++;
            }
            return new HeaderScan(messages, messages.size(), cancelled);
        }
    }

    private static MailMessage mail(long uid, long receivedAt, String sender, String subject,
            MailAttachment... attachments) {
        return new MailMessage(uid, receivedAt, List.of(sender), subject, List.of(attachments));
    }

    @Test
    @DisplayName("只把命中邮件的 PDF 附件放进待下载清单")
    void producesPendingList() {
        List<MailMessage> mails = List.of(
                mail(11, NOV_10, "invoice@meituan.com", "电子发票", new MailAttachment(1, "a.pdf", "application/pdf", 100)),
                mail(12, NOV_10, "newsletter@x.com", "本周资讯", new MailAttachment(1, "b.pdf", "application/pdf", 200)),
                mail(13, NOV_10, "invoice@meituan.com", "对账单", new MailAttachment(1, "c.zip", "application/zip", 300)));
        FakeReader reader = new FakeReader(mails, false);

        ScanResult result = new MailScanner().scan(reader,
                FilterCriteria.of(List.of("invoice@meituan.com"), List.of("发票"), null, null), null, null);

        assertEquals(3, result.scanned());
        assertEquals(1, result.matched(), "只有第 1 封同时满足发件人与关键词");
        assertEquals(1, result.attachments().size());
        assertFalse(result.cancelled());

        PendingAttachment pending = result.attachments().get(0);
        assertEquals(11L, pending.mailUid());
        assertEquals("1:a.pdf", pending.attachmentId());
        assertEquals("application/pdf", pending.contentType());
        assertEquals("发票", pending.nameKeyword(), "命中的关键词要带到落盘阶段用于命名");
    }

    @Test
    @DisplayName("命中但邮件里没有 PDF/压缩包：命中数算 1，待下载为空（R13 汇总 0/0/0）")
    void matchedWithoutPdf() {
        FakeReader reader = new FakeReader(List.of(
                mail(21, NOV_10, "a@b.com", "发票", new MailAttachment(1, "x.docx", "application/msword", 1))), false);

        ScanResult result = new MailScanner().scan(reader, FilterCriteria.all(), null, null);

        assertEquals(1, result.matched());
        assertTrue(result.nothingToDownload());
    }

    @Test
    @DisplayName("无 PDF 附件但正文含雅科贝思：生成正文发票待处理项")
    void producesBodyInvoice() {
        String body = "购方名称：雅科贝思精密机电（上海）有限公司 金额合计：15.00";
        MailMessage m = new MailMessage(55, NOV_10, List.of("a@b.com"), "开具发票", List.of(), body);
        FakeReader reader = new FakeReader(List.of(m), false);

        ScanResult result = new MailScanner().scan(reader, FilterCriteria.all(), null, null);

        assertEquals(1, result.attachments().size());
        PendingAttachment item = result.attachments().get(0);
        assertTrue(item.isBodyInvoice());
        assertEquals(55L, item.mailUid());
        assertEquals(body, item.fileName(), "正文文本要带到下载层供提取链接/渲染");
    }

    @Test
    @DisplayName("无 PDF 附件且正文不含雅科贝思：不生成待处理项")
    void skipsBodyWithoutBuyer() {
        MailMessage m = new MailMessage(56, NOV_10, List.of("a@b.com"), "通知",
                List.of(), "这是一封普通通知邮件");
        FakeReader reader = new FakeReader(List.of(m), false);

        ScanResult result = new MailScanner().scan(reader, FilterCriteria.all(), null, null);

        assertTrue(result.nothingToDownload());
    }

    @Test
    @DisplayName("筛选条件的时间窗口要原样交给读取器（供服务端 SEARCH 缩小候选）")
    void passesWindow() {
        FakeReader reader = new FakeReader(List.of(), false);

        new MailScanner().scan(reader, FilterCriteria.of(List.of(), List.of(), NOV_10, NOV_10 + 1), null, null);

        assertEquals(NOV_10, reader.window.fromMillis());
        assertEquals(NOV_10 + 1, reader.window.toMillis());
    }

    @Test
    @DisplayName("条件全空时窗口为不限，进度回调只由读取器触发")
    void unboundedWindow() {
        FakeReader reader = new FakeReader(List.of(), false);

        new MailScanner().scan(reader, FilterCriteria.all(), null, n -> {
        });

        assertEquals(ScanWindow.ALL, reader.window);
        assertEquals(1, reader.progressCalls);
    }

    @Test
    @DisplayName("中止：返回已扫部分并标记 cancelled，不把未处理算失败")
    void cancelledScan() {
        FeedReader reader = new FeedReader();

        ScanResult result = new MailScanner().scan(reader, FilterCriteria.all(), () -> true, null);

        assertTrue(result.cancelled());
        assertEquals(2, result.scanned());
        assertEquals(1, result.attachments().size());
    }

    /** 模拟"扫到一半被中止"：读取器自己决定只返回 2 封并置 cancelled。 */
    private static final class FeedReader implements MailboxReader {
        @Override
        public HeaderScan readHeaders(ScanWindow window, BooleanSupplier stop, IntConsumer scanned) {
            List<MailMessage> partial = new ArrayList<>();
            partial.add(mail(31, NOV_10, "a@b.com", "发票", new MailAttachment(1, "p.pdf", "application/pdf", 1)));
            partial.add(mail(32, NOV_10, "a@b.com", "发票"));
            return new HeaderScan(partial, 2, true);
        }
    }

    @Test
    @DisplayName("无 PDF 附件但正文含发票号码：生成正文发票待处理项(dev-号码)")
    void producesBodyInvoiceByInvoiceNo() {
        String body = "尊敬的客户：发票号码：26117000001494765678，请查收。";
        MailMessage m = new MailMessage(57, NOV_10, List.of("jd@jd.com"), "您的订单已开票", List.of(), body);
        ScanResult result = new MailScanner().scan(new FakeReader(List.of(m), false),
                FilterCriteria.all(), null, null);

        assertEquals(1, result.attachments().size());
        assertTrue(result.attachments().get(0).isBodyInvoice());
    }

    @Test
    @DisplayName("正文无号码也无雅科贝思，但主题含发票：也要抓(用户新规则)")
    void producesBodyInvoiceBySubject() {
        String body = "您的订单【3631468004195950】已开具电子发票，请点击链接下载。";
        MailMessage m = new MailMessage(58, NOV_10, List.of("customer_service@jd.com"),
                "您的京东订单【3631468004195950】电子发票已开具", List.of(), body);
        ScanResult result = new MailScanner().scan(new FakeReader(List.of(m), false),
                FilterCriteria.all(), null, null);

        assertEquals(1, result.attachments().size());
        assertTrue(result.attachments().get(0).isBodyInvoice());
    }

    @Test
    @DisplayName("主题与正文都没有发票信息：不生成待处理项")
    void skipsNonInvoiceMail() {
        MailMessage m = new MailMessage(59, NOV_10, List.of("news@x.com"), "本周资讯",
                List.of(), "这是一封普通营销邮件");
        ScanResult result = new MailScanner().scan(new FakeReader(List.of(m), false),
                FilterCriteria.all(), null, null);

        assertTrue(result.nothingToDownload());
    }

    @Test
    @DisplayName("主题含发票但正文为空：不生成正文项（没内容可解析）")
    void skipsEmptyBody() {
        MailMessage m = new MailMessage(60, NOV_10, List.of("a@b.com"), "电子发票", List.of(), null);
        ScanResult result = new MailScanner().scan(new FakeReader(List.of(m), false),
                FilterCriteria.all(), null, null);

        assertTrue(result.nothingToDownload());
    }

    @Test
    @DisplayName("null 条件按全收处理，不抛 NPE")
    void nullCriteria() {
        FakeReader reader = new FakeReader(List.of(mail(41, NOV_10, "a@b.com", "x")), false);

        ScanResult result = new MailScanner().scan(reader, null, null, null);

        assertEquals(1, result.matched());
        assertTrue(result.nothingToDownload());
    }
}
