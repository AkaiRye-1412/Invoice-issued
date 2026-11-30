package com.invoice.grabber.infra.mail;

import java.util.List;

/**
 * 扫描阶段的一封邮件摘要：只有头部信息与附件元数据，**不含正文**（01 §二 M3 取数策略）。
 *
 * @param uid          IMAP UID（文件夹内唯一，参与去重键）
 * @param receivedAt   到达时间（IMAP {@code INTERNALDATE}）的 Unix 毫秒。
 *                     筛选与归档都必须用它，**不用 Date 头**（03 §3.1 日期边界语义）
 * @param from         发件人地址（addr-spec，可能为空列表）
 * @param subject      主题，已做 RFC 2047 解码；无主题为 {@code null}
 * @param attachments  本封邮件的全部附件（含非 PDF，序号从 1 连续）
 */
public record MailMessage(long uid, long receivedAt, List<String> from, String subject,
        List<MailAttachment> attachments) {

    public MailMessage {
        from = from == null ? List.of() : List.copyOf(from);
        attachments = attachments == null ? List.of() : List.copyOf(attachments);
    }
}
