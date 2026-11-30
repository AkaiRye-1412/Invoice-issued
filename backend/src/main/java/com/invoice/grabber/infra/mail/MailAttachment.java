package com.invoice.grabber.infra.mail;

/**
 * 一封邮件里的一个附件（只含扫描阶段能拿到的元数据，不含字节）。
 *
 * @param index       附件在本封邮件**全部附件**（不分类型）中的序号，**从 1 开始**；
 *                    非 PDF 附件也占位，避免以后新增一个非 PDF 附件导致后续序号漂移（03 §3.2）
 * @param fileName    解码后的原始文件名，可能为 {@code null}（没有 filename/name 参数）
 * @param contentType 形如 {@code application/pdf}，小写；未知时为 {@code application/octet-stream}
 * @param size        BODYSTRUCTURE 给出的字节数；未知为 0
 */
public record MailAttachment(int index, String fileName, String contentType, long size) {

    /**
     * 去重键 {@code attachment_id}：{@code "序号:原文件名"}（03 §3.2）。
     *
     * <p>文件名用**未清洗**的原始名，不含重名追加的序号——与落盘名 {@code file_name} 刻意区分。
     * 无文件名时退化为 {@code "序号:"}，仍然是稳定键（不随落盘改名而变）。
     */
    public String attachmentId() {
        return index + ":" + (fileName == null ? "" : fileName);
    }
}
