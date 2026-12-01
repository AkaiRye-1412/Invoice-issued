package com.invoice.grabber.service.download;

/**
 * 单个附件的下载结果（成功 / 内容重复 / 失败），供编排层计数与写日志。
 *
 * @param mailUid      IMAP UID
 * @param attachmentId 去重键，写 {@code grab_record} 时用它
 * @param fileName     原始附件名（未清洗），日志里展示用
 * @param success      是否拿到了内容（内容重复也算拿到了，只是没写新文件）
 * @param duplicate    同一份内容已在盘上（同名同大小，或同发票号码），本次没写新文件（计入"跳过"）
 * @param filtered     按规则不落盘（如顺丰运单明细、既无发票号码也无目标抬头），
 *                     计入"跳过"，且**不写记录**，否则下次内容变化了也抓不到
 * @param relativePath 内容所在文件的相对路径；失败/过滤为 {@code null}
 * @param size         实际字节数；失败/过滤为 0
 * @param reason       失败/过滤原因（可直接展示的中文短句）；成功为 {@code null}
 * @param invoiceNo    识别出的发票号码，供去重与落库；未识别为 {@code null}
 */
public record DownloadResult(long mailUid, String attachmentId, String fileName, boolean success,
        boolean duplicate, boolean filtered, String relativePath, long size, String reason,
        String invoiceNo) {

    /** 兼容旧调用：无发票号码。 */
    public DownloadResult(long mailUid, String attachmentId, String fileName, boolean success,
            boolean duplicate, boolean filtered, String relativePath, long size, String reason) {
        this(mailUid, attachmentId, fileName, success, duplicate, filtered, relativePath, size, reason, null);
    }

    public static DownloadResult ok(long mailUid, String attachmentId, String fileName,
            String relativePath, long size) {
        return ok(mailUid, attachmentId, fileName, relativePath, size, null);
    }

    public static DownloadResult ok(long mailUid, String attachmentId, String fileName,
            String relativePath, long size, String invoiceNo) {
        return new DownloadResult(mailUid, attachmentId, fileName, true, false, false, relativePath, size,
                null, invoiceNo);
    }

    /** 同名同大小已在盘上：内容不重复保存，但记录照写（否则下轮又要下一遍）。 */
    public static DownloadResult duplicate(long mailUid, String attachmentId, String fileName,
            String relativePath, long size) {
        return duplicate(mailUid, attachmentId, fileName, relativePath, size, null, null);
    }

    public static DownloadResult duplicate(long mailUid, String attachmentId, String fileName,
            String relativePath, long size, String invoiceNo, String note) {
        return new DownloadResult(mailUid, attachmentId, fileName, true, true, false, relativePath, size,
                note, invoiceNo);
    }

    /** 按规则不落盘：不写记录，下轮重新判定。 */
    public static DownloadResult filtered(long mailUid, String attachmentId, String fileName, String reason) {
        return new DownloadResult(mailUid, attachmentId, fileName, false, false, true, null, 0, reason, null);
    }

    public static DownloadResult failed(long mailUid, String attachmentId, String fileName, String reason) {
        return new DownloadResult(mailUid, attachmentId, fileName, false, false, false, null, 0, reason, null);
    }
}
