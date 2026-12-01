package com.invoice.grabber.service.filter;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import com.invoice.grabber.infra.mail.MailAttachment;
import com.invoice.grabber.infra.mail.MailMessage;

class MailFilterTest {

    private static final long NOV_10 = 1794240000000L; // 2026-11-10 00:00:00 +0800

    private static MailMessage message(long receivedAt, String sender, String subject,
            MailAttachment... attachments) {
        return new MailMessage(1L, receivedAt, List.of(sender), subject, List.of(attachments));
    }

    @Test
    @DisplayName("三类条件全空：全收（R7）")
    void emptyCriteriaMatchesAll() {
        MailFilter filter = new MailFilter(FilterCriteria.all());
        assertTrue(filter.matches(message(NOV_10, "a@b.com", "随便")));
    }

    @Test
    @DisplayName("发件人：完整地址相等、忽略大小写，不做后缀匹配")
    void senderMatch() {
        MailFilter filter = new MailFilter(FilterCriteria.of(List.of("Invoice@Meituan.com"), List.of(), null, null));
        assertTrue(filter.matches(message(NOV_10, "invoice@meituan.com", "x")));
        assertFalse(filter.matches(message(NOV_10, "invoice@meituan.com.cn", "x")), "不能后缀误命中");
        assertFalse(filter.matches(message(NOV_10, "other@meituan.com", "x")));
    }

    @Test
    @DisplayName("发件人：多个地址任一命中")
    void sendersAny() {
        MailFilter filter = new MailFilter(FilterCriteria.of(List.of("a@x.com", "b@y.com"), List.of(), null, null));
        assertTrue(filter.matches(message(NOV_10, "b@y.com", "x")));
        assertFalse(filter.matches(message(NOV_10, "c@z.com", "x")));
    }

    @Test
    @DisplayName("关键词：主题包含即命中，忽略大小写")
    void keywordContains() {
        MailFilter filter = new MailFilter(FilterCriteria.of(List.of(), List.of("Invoice"), null, null));
        assertTrue(filter.matches(message(NOV_10, "a@b.com", "Your INVOICE #123")));
        assertFalse(filter.matches(message(NOV_10, "a@b.com", "Re: 会议纪要")));
    }

    @Test
    @DisplayName("命中关键词：返回配置原样（大小写不变），多个按配置顺序取第一个")
    void matchedKeyword() {
        MailFilter filter = new MailFilter(
                FilterCriteria.of(List.of(), List.of("中国石化", "SF Express"), null, null));
        assertEquals("中国石化",
                filter.matchedKeyword(message(NOV_10, "a@b.com", "中国石化 与 SF 的发票")));
        assertEquals("SF Express",
                filter.matchedKeyword(message(NOV_10, "a@b.com", "您的 sf express 运单")));
        assertNull(filter.matchedKeyword(message(NOV_10, "a@b.com", "会议纪要")));
    }

    @Test
    @DisplayName("未配置关键词时不返回命名词（全收场景沿用原附件名）")
    void noMatchedKeywordWhenEmpty() {
        MailFilter filter = new MailFilter(FilterCriteria.all());
        assertNull(filter.matchedKeyword(message(NOV_10, "a@b.com", "任意主题")));
    }

    @Test
    @DisplayName("关键词：无主题不命中（不能因为 null 就放行）")
    void keywordWithNullSubject() {
        MailFilter filter = new MailFilter(FilterCriteria.of(List.of(), List.of("发票"), null, null));
        assertFalse(filter.matches(message(NOV_10, "a@b.com", null)));
    }

    @Test
    @DisplayName("关键词：多个取「或」")
    void keywordsAny() {
        MailFilter filter = new MailFilter(FilterCriteria.of(List.of(), List.of("发票", "报销"), null, null));
        assertTrue(filter.matches(message(NOV_10, "a@b.com", "11月报销明细")));
        assertTrue(filter.matches(message(NOV_10, "a@b.com", "电子发票")));
    }

    @Test
    @DisplayName("时间：闭区间，两端都含")
    void dateInclusive() {
        MailFilter filter = new MailFilter(FilterCriteria.of(List.of(), List.of(), NOV_10, NOV_10 + 1000));
        assertTrue(filter.matches(message(NOV_10, "a@b.com", "x")), "左端必须含");
        assertTrue(filter.matches(message(NOV_10 + 1000, "a@b.com", "x")), "右端必须含");
        assertFalse(filter.matches(message(NOV_10 - 1, "a@b.com", "x")));
        assertFalse(filter.matches(message(NOV_10 + 1001, "a@b.com", "x")));
    }

    @Test
    @DisplayName("三类条件之间是「且」")
    void conditionsAreAnd() {
        MailFilter filter = new MailFilter(FilterCriteria.of(List.of("a@b.com"), List.of("发票"),
                NOV_10, NOV_10 + 1000));

        assertTrue(filter.matches(message(NOV_10 + 1, "a@b.com", "发票")));
        assertFalse(filter.matches(message(NOV_10 + 1, "c@d.com", "发票")), "发件人不符");
        assertFalse(filter.matches(message(NOV_10 + 1, "a@b.com", "对账单")), "关键词不符");
        assertFalse(filter.matches(message(NOV_10 + 5000, "a@b.com", "发票")), "时间不符");
    }

    @Test
    @DisplayName("发票附件挑选：PDF 与压缩包都要，图片等忽略，序号沿用扫描阶段的编号")
    void pickPdfAttachments() {
        MailFilter filter = new MailFilter(FilterCriteria.all());
        MailMessage message = new MailMessage(9L, NOV_10, List.of("a@b.com"), "账单", List.of(
                new MailAttachment(1, "苏E26L2A_20260904113101.zip", "application/octet-stream", 10),
                new MailAttachment(2, "invoice.pdf", "application/pdf", 20),
                new MailAttachment(3, "scan.jpg", "application/pdf", 30),
                new MailAttachment(4, "运单明细.docx", "application/msword", 40)));

        List<MailAttachment> pdfs = filter.pdfAttachments(message);

        assertEquals(3, pdfs.size());
        assertEquals("1:苏E26L2A_20260904113101.zip", pdfs.get(0).attachmentId(),
                "压缩包也要进清单：包内可能有发票 PDF");
        assertEquals("2:invoice.pdf", pdfs.get(1).attachmentId());
        assertEquals("3:scan.jpg", pdfs.get(2).attachmentId(), "MIME 命中时保留原序号");
    }
}
