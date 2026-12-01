package com.invoice.grabber.service.orchestrator;

/**
 * 将要写入 {@code grab_record} 的一行（03 §3.2）。
 *
 * <p>{@code attachmentId} 是**未清洗的原名**拼出的去重键，{@code fileName} 是清洗后
 * （可能带重名序号）的实际落盘名——两者刻意区分，清洗规则以后再调整也不会让历史记录失效。
 *
 * @param saveDir      保存根目录原值（落盘当时的快照）
 * @param folder       邮件文件夹，当前固定 {@code INBOX}
 * @param mailUid      IMAP UID
 * @param attachmentId 去重键 {@code "序号:原文件名"}
 * @param fileName     实际落盘文件名
 * @param filePath     相对保存根目录的路径，现在是文件名，如 {@code 发票.pdf}
 * @param fileSize     字节数
 * @param savedAt      落盘完成时间（毫秒）
 * @param invoiceNo    发票号码（跨邮件去重键），未识别为 {@code null}
 */
public record GrabRecord(String saveDir, String folder, long mailUid, String attachmentId,
        String fileName, String filePath, long fileSize, long savedAt, String invoiceNo) {

    /** 兼容旧调用：无发票号码。 */
    public GrabRecord(String saveDir, String folder, long mailUid, String attachmentId,
            String fileName, String filePath, long fileSize, long savedAt) {
        this(saveDir, folder, mailUid, attachmentId, fileName, filePath, fileSize, savedAt, null);
    }
}
