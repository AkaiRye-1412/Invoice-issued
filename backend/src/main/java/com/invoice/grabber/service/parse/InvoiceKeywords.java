package com.invoice.grabber.service.parse;

/**
 * 发票业务关键词，供扫描层与解析层共用，避免"雅科贝思"在多处硬编码不一致。
 */
public final class InvoiceKeywords {

    /** 目标购买方关键词：正文或 PDF 命中即视为目标发票。 */
    public static final String BUYER = "雅科贝思";

    private InvoiceKeywords() {
    }
}
