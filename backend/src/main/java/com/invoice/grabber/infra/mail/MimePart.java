package com.invoice.grabber.infra.mail;

/**
 * MIME 叶子节点的归一化描述。
 *
 * <p>存在的意义：扫描阶段从 IMAP {@code BODYSTRUCTURE} 拿结构、下载阶段从
 * {@code jakarta.mail.Part} 拿结构，两者形状不同但都能归一到这四个字段，
 * 于是"哪些算附件、序号怎么排"只需要实现一次（{@link AttachmentIndex}），
 * 两个阶段不会因为遍历口径不一致而错位。
 *
 * @param disposition 内容处置，{@code attachment} / {@code inline} / {@code null}
 * @param fileName    filename（优先）或 name 参数，已解码；无则 {@code null}
 * @param contentType 形如 {@code application/pdf}，小写
 * @param size        字节数；未知为 0
 */
public record MimePart(String disposition, String fileName, String contentType, long size) {
}
