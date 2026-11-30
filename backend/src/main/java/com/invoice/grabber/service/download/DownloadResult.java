package com.invoice.grabber.service.download;

/**
 * 单个附件的下载结果（成功或失败），供编排层计数与写日志。
 *
 * @param mailUid      IMAP UID
 * @param attachmentId 去重键，M6 落盘成功后用它写 {@code grab_record}
 * @param fileName     原始附件名（未清洗），日志里展示用
 * @param success      成功与否
 * @param relativePath 成功后相对保存根目录的路径；失败为 {@code null}
 * @param size         成功后实际字节数；失败为 0
 * @param reason       失败原因（可直接展示的中文短句）；成功为 {@code null}
 */
public record DownloadResult(long mailUid, String attachmentId, String fileName, boolean success,
        String relativePath, long size, String reason) {

    public static DownloadResult ok(long mailUid, String attachmentId, String fileName,
            String relativePath, long size) {
        return new DownloadResult(mailUid, attachmentId, fileName, true, relativePath, size, null);
    }

    public static DownloadResult failed(long mailUid, String attachmentId, String fileName, String reason) {
        return new DownloadResult(mailUid, attachmentId, fileName, false, null, 0, reason);
    }
}
