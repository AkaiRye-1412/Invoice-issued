package com.invoice.grabber.service.filter;

/**
 * 待下载的一个 PDF 附件（M3 的产出，M4 的输入）。
 *
 * @param mailUid      IMAP UID，M4 用它定位邮件
 * @param attachmentId 去重键 {@code "序号:原文件名"}（03 §3.2）
 * @param fileName     解码后的原始文件名，可能为 {@code null}
 * @param contentType  形如 {@code application/pdf}
 * @param size         BODYSTRUCTURE 给出的字节数；未知为 0
 */
public record PendingAttachment(long mailUid, String attachmentId, String fileName,
        String contentType, long size) {
}
