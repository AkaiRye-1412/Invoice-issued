package com.invoice.grabber.service.parse;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.io.InputStream;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/** 用真实发票 PDF 验证内容筛选、类别识别与金额提取（避免只测正则字符串）。 */
class InvoiceParserTest {

    private final InvoiceParser parser = new InvoiceParser();

    private InvoiceInfo parse(String resource) throws IOException {
        try (InputStream in = getClass().getResourceAsStream("/invoices/" + resource)) {
            assertNotNull(in, "测试资源缺失：" + resource);
            return parser.parse(in);
        }
    }

    @Test
    @DisplayName("成品油发票：命中雅科贝思、识别为油票、取价税合计 415.00")
    void oilInvoice() throws Exception {
        InvoiceInfo info = parse("oil.pdf");
        assertTrue(info.buyerHit());
        assertFalse(info.shouldSkip());
        assertEquals("油票", info.category());
        assertEquals("415.00", info.amount());
        assertTrue(info.canNameByContent());
    }

    @Test
    @DisplayName("住宿发票：识别为住宿、金额 317.00")
    void hotelInvoice() throws Exception {
        InvoiceInfo info = parse("hotel.pdf");
        assertTrue(info.buyerHit());
        assertEquals("住宿", info.category());
        assertEquals("317.00", info.amount());
    }

    @Test
    @DisplayName("顺丰电子发票识别为顺丰；运单明细应过滤")
    void sfInvoices() throws Exception {
        InvoiceInfo invoice = parse("sf.pdf");
        assertTrue(invoice.buyerHit());
        assertEquals("顺丰", invoice.category());
        assertEquals("32.00", invoice.amount());
        assertFalse(invoice.shouldSkip());

        InvoiceInfo detail = parse("sf-detail.pdf");
        assertEquals("顺丰", detail.category());
        assertTrue(detail.skipReason() != null && detail.skipReason().contains("运单明细"));
        assertTrue(detail.shouldSkip());
    }

    @Test
    @DisplayName("通行费发票：（小写）后金额/税额排在价税合计前，仍取价税合计 15.00")
    void tollInvoiceAmount() throws Exception {
        InvoiceInfo info = parse("toll-henan.pdf");
        assertTrue(info.buyerHit());
        assertEquals("过路费", info.category());
        assertEquals("15.00", info.amount());
    }

    @Test
    @DisplayName("阿里电商发票（数据线）：命中雅科贝思，价税合计 20.65，未分类兜底(dev-阿里)")
    void aliOnlineInvoice() throws Exception {
        InvoiceInfo info = parse("ali-online.pdf");
        assertTrue(info.buyerHit());
        assertEquals("20.65", info.amount());
        assertEquals("未分类", info.category());
        assertFalse(info.shouldSkip());
    }

    @Test
    @DisplayName("酒店结账单不含雅科贝思：判为应过滤")
    void buyerMissIsFiltered() throws Exception {
        InvoiceInfo info = parse("no-buyer.pdf");
        assertFalse(info.buyerHit());
        assertTrue(info.shouldSkip());
    }

    @Test
    @DisplayName("通信费发票：识别为通信费，金额 149.00")
    void telecomInvoice() throws Exception {
        InvoiceInfo info = parse("telecom.pdf");
        assertTrue(info.buyerHit());
        assertEquals("通信费", info.category());
        assertEquals("149.00", info.amount());
    }

    @Test
    @DisplayName("类别识别：车票/停车费/过路费关键词")
    void categoryRules() {
        assertEquals("车票", InvoiceParser.categoryOf("铁路电子客票 12306"));
        assertEquals("停车费", InvoiceParser.categoryOf("停车费 电子发票"));
        assertEquals("过路费", InvoiceParser.categoryOf("通行费电子发票"));
        assertEquals("通信费", InvoiceParser.categoryOf("通信服务费"));
        assertEquals("交通费", InvoiceParser.categoryOf("河南交通投资集团 交通服务"));
        assertEquals("交通费", InvoiceParser.categoryOf("网约车电子发票"));
        assertEquals("餐饮费", InvoiceParser.categoryOf("西安市高新区流火烤肉店 餐饮服务"));
        assertEquals("餐饮费", InvoiceParser.categoryOf("餐费 电子发票"));
        assertEquals("未分类", InvoiceParser.categoryOf("某不知名服务"));
    }

    @Test
    @DisplayName("金额识别兜底：任意 ¥ 金额中的最大值")
    void amountFallback() {
        assertEquals("99.50", InvoiceParser.amountOf("金额 ¥10.00 其他 ¥99.50"));
    }

    @Test
    @DisplayName("发票号码识别：数电票 20 位（标签与号码隔着整段表格文本也能取到）")
    void invoiceNoOf() {
        // 标签与号码隔着一大段表格文本（实测 PDF 文本顺序如此）
        assertEquals("26612000001755036961", InvoiceParser.invoiceNoOf(
                "发票号码：\n开票日期：\n购\n买\n方\n信\n息\n统一社会信用代码/纳税人识别号："
                        + "\n名称：\n26612000001755036961\n2026年09月02日"));
        // 紧跟标签
        assertEquals("26117000001494765678", InvoiceParser.invoiceNoOf(
                "发票号码：26117000001494765678 开票日期：2026年12月01日"));
        // 旧版 8 位
        assertEquals("12345678", InvoiceParser.invoiceNoOf("发票代码：031002100311 发票号码：12345678"));
        // 完全没有
        assertEquals(null, InvoiceParser.invoiceNoOf("这是一张没有号码的结账单"));
    }

    @Test
    @DisplayName("保留条件改为含发票号码：无雅科贝思但有号码也保留(dev-号码)")
    void keepsByInvoiceNoWithoutBuyer() {
        String text = "发票号码：26117000001494765678 价税合计（小写）¥100.00 某公司";
        InvoiceInfo info = new InvoiceInfo(text, InvoiceParser.invoiceNoOf(text), false, "未分类", "100.00", null);
        assertFalse(info.buyerHit());
        assertFalse(info.shouldSkip(), "有发票号码就应当保留，不再要求雅科贝思");
    }

    @Test
    @DisplayName("既无号码也无雅科贝思才过滤")
    void skipWhenNeither() {
        InvoiceInfo info = new InvoiceInfo("酒店结账单 合计 317.00", null, false, "未分类", "317.00", null);
        assertTrue(info.shouldSkip());
    }
}
