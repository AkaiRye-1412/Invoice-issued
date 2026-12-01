package com.invoice.grabber.service.filter;

/**
 * 待下载的一个 PDF 附件（M3 的产出，M4/M5 的输入）。
 *
 * <p>{@code receivedAt} 与 {@code index} 是 M4 才需要的信息，M3 产出时一并带上：
 * 前者决定归档到哪个月份目录（必须与筛选同源，03 §3.1），后者决定在邮件里取第几个附件
 * （与 {@link #attachmentId()} 的序号同源，避免再去反解字符串）。
 *
 * @param mailUid      IMAP UID，M4 用它定位邮件
 * @param receivedAt   到达时间（INTERNALDATE）毫秒
 * @param index        附件在本封邮件**全部附件**中的序号，从 1 开始（非 PDF 也占位）
 * @param attachmentId 去重键 {@code "序号:原文件名"}（03 §3.2）
 * @param fileName     解码后的原始文件名，可能为 {@code null}
 * @param contentType  形如 {@code application/pdf}
 * @param size         BODYSTRUCTURE 给出的字节数；未知为 0
 * @param nameKeyword  主题命中的关键词（配置原样），供落盘命名；未命中为 {@code null}
 */
public record PendingAttachment(long mailUid, long receivedAt, int index, String attachmentId,
        String fileName, String contentType, long size, String nameKeyword) {

    /** 测试与无需命名的调用方：不带关键词。 */
    public PendingAttachment(long mailUid, long receivedAt, int index, String attachmentId,
            String fileName, String contentType, long size) {
        this(mailUid, receivedAt, index, attachmentId, fileName, contentType, size, null);
    }

    /** 正文发票项的 attachmentId 前缀：扫描层用它标记"发票信息在正文里、没有 PDF 附件"。 */
    static final String BODY_PREFIX = "body:";

    /** 构造一个"正文发票"待处理项：index=0、attachmentId 带 body: 前缀、fileName 承载正文文本。 */
    public static PendingAttachment bodyInvoice(long mailUid, long receivedAt, String bodyText) {
        return new PendingAttachment(mailUid, receivedAt, 0, BODY_PREFIX + mailUid,
                bodyText, "text/plain", bodyText == null ? 0 : bodyText.length(), null);
    }

    /** 是否为"正文发票"项（需从正文提取链接或渲染 PDF，而非按序号取附件）。 */
    public boolean isBodyInvoice() {
        return index == 0 || (attachmentId != null && attachmentId.startsWith(BODY_PREFIX));
    }
}
