package com.invoice.grabber.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;

/**
 * grab_record 表：每个**成功落盘**的 PDF 附件一行（03 §3.2）。
 *
 * <p>去重键 {@code (save_dir, folder, mail_uid, attachment_id)} 由数据库唯一索引兜底；
 * {@code attachment_id} 用未清洗的原名，{@code file_name} 才是清洗+序号后的落盘名。
 */
@TableName("grab_record")
public class GrabRecordEntity {

    @TableId(type = IdType.AUTO)
    private Long id;
    private String saveDir;
    private String folder;
    /** IMAP UID 是 32 位无符号，必须用 Long，避免超过 Integer.MAX_VALUE 时截断。 */
    private Long mailUid;
    private String attachmentId;
    private String fileName;
    private String filePath;
    private Long fileSize;
    private Long savedAt;
    /** 发票号码：跨邮件的去重键（2026-12-01 用户新规则），未识别为 {@code null}。 */
    private String invoiceNo;
    private Long createdAt;
    private Long updatedAt;

    public Long getId() {
        return id;
    }

    public void setId(Long id) {
        this.id = id;
    }

    public String getSaveDir() {
        return saveDir;
    }

    public void setSaveDir(String saveDir) {
        this.saveDir = saveDir;
    }

    public String getFolder() {
        return folder;
    }

    public void setFolder(String folder) {
        this.folder = folder;
    }

    public Long getMailUid() {
        return mailUid;
    }

    public void setMailUid(Long mailUid) {
        this.mailUid = mailUid;
    }

    public String getAttachmentId() {
        return attachmentId;
    }

    public void setAttachmentId(String attachmentId) {
        this.attachmentId = attachmentId;
    }

    public String getFileName() {
        return fileName;
    }

    public void setFileName(String fileName) {
        this.fileName = fileName;
    }

    public String getFilePath() {
        return filePath;
    }

    public void setFilePath(String filePath) {
        this.filePath = filePath;
    }

    public Long getFileSize() {
        return fileSize;
    }

    public void setFileSize(Long fileSize) {
        this.fileSize = fileSize;
    }

    public Long getSavedAt() {
        return savedAt;
    }

    public void setSavedAt(Long savedAt) {
        this.savedAt = savedAt;
    }

    public String getInvoiceNo() {
        return invoiceNo;
    }

    public void setInvoiceNo(String invoiceNo) {
        this.invoiceNo = invoiceNo;
    }

    public Long getCreatedAt() {
        return createdAt;
    }

    public void setCreatedAt(Long createdAt) {
        this.createdAt = createdAt;
    }

    public Long getUpdatedAt() {
        return updatedAt;
    }

    public void setUpdatedAt(Long updatedAt) {
        this.updatedAt = updatedAt;
    }
}
