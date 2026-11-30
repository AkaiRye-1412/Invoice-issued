package com.invoice.grabber.service.filter;

/**
 * 待下载的一个 PDF 附件（M3 的产出，M4/M5 的输入）。
 *
 * <p>{@code receivedAt} 与 {@code index} 是 M4 才需要的信息，M3 产出时一并带上：
 * 前者决定归档到哪个月份目录（必须与筛选同源，03 §3.1），后者决定在邮件里取第几个附件
 * （与 {@link #attachmentId()} 的序号同源，避免再去反解字符串）。
 *
 * @param mailUid      IMAP UID，M4 用它定位邮件
 * @param receivedAt   到达时间（INTERNALDATE）毫秒，M5 用它算 {@code 年/月} 目录
 * @param index        附件在本封邮件**全部附件**中的序号，从 1 开始（非 PDF 也占位）
 * @param attachmentId 去重键 {@code "序号:原文件名"}（03 §3.2）
 * @param fileName     解码后的原始文件名，可能为 {@code null}
 * @param contentType  形如 {@code application/pdf}
 * @param size         BODYSTRUCTURE 给出的字节数；未知为 0
 */
public record PendingAttachment(long mailUid, long receivedAt, int index, String attachmentId,
        String fileName, String contentType, long size) {
}
