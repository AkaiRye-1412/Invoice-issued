package com.invoice.grabber.service.save;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

import java.time.LocalDate;
import java.time.ZoneId;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import com.invoice.grabber.service.parse.InvoiceInfo;

/** 按「关键词-接收日期」命名的规则验证（2026-12-01 用户需求）。 */
class InvoiceFileNameTest {

    private static long millis(int year, int month, int day) {
        return LocalDate.of(year, month, day).atStartOfDay(ZoneId.systemDefault())
                .toInstant().toEpochMilli();
    }

    @Test
    @DisplayName("命中关键词：关键词-日期.pdf，月日不补零")
    void namedByKeywordAndDate() {
        assertEquals("中国石化-2026-11-7.pdf",
                InvoiceFileName.of("中国石化", millis(2026, 11, 7), "发票.pdf"));
        assertEquals("顺丰-2026-12-15.pdf",
                InvoiceFileName.of("顺丰", millis(2026, 12, 15), "任意原名.pdf"));
    }

    @Test
    @DisplayName("关键词保留配置原样（含大小写），日期取 INTERNALDATE 而非现在时间")
    void keepsKeywordAsConfigured() {
        assertEquals("SF Express-2026-11-8.pdf",
                InvoiceFileName.of("SF Express", millis(2026, 11, 8), null));
    }

    @Test
    @DisplayName("未命中关键词（全收）：沿用原始附件名")
    void keepsOriginalWhenNoKeyword() {
        assertEquals("发票.pdf", InvoiceFileName.of(null, millis(2026, 11, 7), "发票.pdf"));
        assertEquals("发票.pdf", InvoiceFileName.of("  ", millis(2026, 11, 7), "发票.pdf"));
        assertNull(InvoiceFileName.of(null, millis(2026, 11, 7), null));
    }

    @Test
    @DisplayName("内容命名：类别-金额-日期，未分类但有金额也按此格式（阿里数据线发票 dev）")
    void namesByContent() {
        InvoiceInfo oil = new InvoiceInfo("", true, "油票", "415.00", null);
        assertEquals("油票-415.00-2026-10-22.pdf",
                InvoiceFileName.ofInvoice(oil, millis(2026, 10, 22), "原附件.pdf"));

        InvoiceInfo unknown = new InvoiceInfo("", true, "未分类", "20.65", null);
        assertEquals("未分类-20.65-2026-8-24.pdf",
                InvoiceFileName.ofInvoice(unknown, millis(2026, 8, 24), "邮件正文发票"),
                "金额已识别时不应退化成丢金额的兜底名");
    }

    @Test
    @DisplayName("内容命名兜底：金额没识别出来才保留原附件名")
    void fallsBackWhenAmountMissing() {
        InvoiceInfo noAmount = new InvoiceInfo("", true, "未分类", null, null);
        assertEquals("未分类-邮件正文发票-2026-8-24.pdf",
                InvoiceFileName.ofInvoice(noAmount, millis(2026, 8, 24), "邮件正文发票"));
    }
}
