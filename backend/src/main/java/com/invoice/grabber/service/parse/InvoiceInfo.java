package com.invoice.grabber.service.parse;

/**
 * 从一张发票 PDF 里解析出来的业务信息，供筛选、去重与命名使用。
 *
 * @param text       PDF 提取出的全文（测试与排障用）
 * @param invoiceNo  发票号码（如 {@code 26442000009606541036}），未识别为 {@code null}。
 *                   既是「这是不是一张发票」的主要判据，也是跨邮件的去重键
 * @param buyerHit   购买方是否命中目标抬头「雅科贝思」（仅在没识别到号码时作兜底判据）
 * @param category   识别出的发票类别标签（如 {@code 油票}），未能识别为 {@code 未分类}
 * @param amount     识别出的价税合计金额（如 {@code 415.00}），未能识别为 {@code null}
 * @param skipReason 过滤原因（非空即跳过）；当前用于「顺丰运单明细」。null 表示不过滤
 */
public record InvoiceInfo(String text, String invoiceNo, boolean buyerHit, String category,
        String amount, String skipReason) {

    /** 兼容旧调用（4 参）：无发票号码、无过滤原因。 */
    public InvoiceInfo(String text, boolean buyerHit, String category, String amount) {
        this(text, null, buyerHit, category, amount, null);
    }

    /** 兼容旧调用（5 参）：无发票号码。 */
    public InvoiceInfo(String text, boolean buyerHit, String category, String amount, String skipReason) {
        this(text, null, buyerHit, category, amount, skipReason);
    }

    /** 由解析层构造，携带发票号码与过滤原因。 */
    public static InvoiceInfo of(String text, String invoiceNo, boolean buyerHit, String category,
            String amount, String skipReason) {
        return new InvoiceInfo(text, invoiceNo, buyerHit, category, amount, skipReason);
    }

    /**
     * 是否应当跳过（不落盘、不记库）。
     *
     * <p>保留条件（2026-12-01 用户新规则）：只要内容里含有<b>发票号码</b>就是一张发票，予以保存；
     * 「雅科贝思」只在没识别到号码时兜底（少数定额票/行程单没有号码）。
     * 显式标记的 {@link #skipReason()}（如顺丰运单明细）优先级最高。
     */
    public boolean shouldSkip() {
        if (skipReason != null && !skipReason.isBlank()) {
            return true;
        }
        return invoiceNo == null && !buyerHit;
    }

    /**
     * 类别与金额齐全，可按「类别-金额-日期」命名。
     * <p>「未分类」是一个合法的类别标签（如数据线、办公用品等不在预设清单里的商品），
     * 只要金额识别成功，仍按统一格式命名，避免退化成「未分类-邮件正文发票-日期」这种丢金额的名字；
     * 只有连金额都没识别出来时，才回退到保留原附件名的兜底。
     */
    public boolean canNameByContent() {
        return category != null && !category.isBlank()
                && amount != null && !amount.isBlank();
    }
}
