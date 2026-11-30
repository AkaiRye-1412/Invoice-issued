package com.invoice.grabber.service.download;

/**
 * 单个附件的下载结果（成功 / 内容重复 / 失败），供编排层计数与写日志。
 *
 * @param mailUid      IMAP UID
 * @param attachmentId 去重键，写 {@code grab_record} 时用它
 * @param fileName     原始附件名（未清洗），日志里展示用
 * @param success      是否拿到了内容（内容重复也算拿到了，只是没写新文件）
 * @param duplicate    同名同大小的文件已在盘上，本次没写新文件（计入"跳过"而非"成功"）
 * @param relativePath 内容所在文件的相对路径；失败为 {@code null}
 * @param size         实际字节数；失败为 0
 * @param reason       失败原因（可直接展示的中文短句）；成功为 {@code null}
 */
public record DownloadResult(long mailUid, String attachmentId, String fileName, boolean success,
        boolean duplicate, String relativePath, long size, String reason) {

    public static DownloadResult ok(long mailUid, String attachmentId, String fileName,
            String relativePath, long size) {
        return new DownloadResult(mailUid, attachmentId, fileName, true, false, relativePath, size, null);
    }

    /** 同名同大小已在盘上：内容不重复保存，但记录照写（否则下轮又要下一遍）。 */
    public static DownloadResult duplicate(long mailUid, String attachmentId, String fileName,
            String relativePath, long size) {
        return new DownloadResult(mailUid, attachmentId, fileName, true, true, relativePath, size, null);
    }

    public static DownloadResult failed(long mailUid, String attachmentId, String fileName, String reason) {
        return new DownloadResult(mailUid, attachmentId, fileName, false, false, null, 0, reason);
    }
}
