package com.invoice.grabber.infra.mail;

import java.util.List;

/**
 * 扫描阶段的一封邮件摘要：头部信息、附件元数据，以及（按需读取的）正文文本。
 *
 * <p>头部与附件元数据仍是主取数路径（01 §二 M3）。正文只在"无 PDF 附件"时才按需读取，
 * 用于识别"发票信息写在正文里、靠下载链接而非附件给出"的邮件（2026-12-01 用户新增需求）。
 *
 * @param uid          IMAP UID（文件夹内唯一，参与去重键）
 * @param receivedAt   到达时间（IMAP {@code INTERNALDATE}）的 Unix 毫秒。
 *                     筛选与归档都必须用它，**不用 Date 头**（03 §3.1 日期边界语义）
 * @param from         发件人地址（addr-spec，可能为空列表）
 * @param subject      主题，已做 RFC 2047 解码；无主题为 {@code null}
 * @param attachments  本封邮件的全部附件（含非 PDF，序号从 1 连续）
 * @param bodyText     正文纯文本（text/* 去标签后）；未读取时为 {@code null}
 */
public record MailMessage(long uid, long receivedAt, List<String> from, String subject,
        List<MailAttachment> attachments, String bodyText) {

    public MailMessage {
        from = from == null ? List.of() : List.copyOf(from);
        attachments = attachments == null ? List.of() : List.copyOf(attachments);
    }

    /** 兼容旧调用：不带正文。 */
    public MailMessage(long uid, long receivedAt, List<String> from, String subject,
            List<MailAttachment> attachments) {
        this(uid, receivedAt, from, subject, attachments, null);
    }

    /** 带正文的副本（读取正文后替换原对象）。 */
    public MailMessage withBody(String text) {
        return new MailMessage(uid, receivedAt, from, subject, attachments, text);
    }
}
