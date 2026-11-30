package com.invoice.grabber.service.filter;

import java.util.List;
import java.util.Locale;

import com.invoice.grabber.infra.mail.MailAttachment;
import com.invoice.grabber.infra.mail.MailMessage;

/**
 * 邮件命中判定（R7 / R15）。
 *
 * <p>组合规则：三类条件之间为「且」；同一类里的多项为「任一命中」。
 * 空的条件 = 不限（三类全空 = 全收）。
 *
 * <p>两个实现口径（需求未写死，本次拍板并记入 02 §5.6）：
 * <ol>
 *   <li><b>发件人</b>：与邮件的 From 地址**整体相等**（忽略大小写），不做域名后缀匹配——
 *       输入框已校验为完整邮箱，支持 {@code @qq.com} 这类后缀会带来"我以为只收这个域名"的误解；</li>
 *   <li><b>关键词</b>：主题**包含**任一关键词，忽略大小写（中文不受影响）；
 *       多个关键词取「或」，与发件人白名单保持一致——要求"全部命中"会让配置几乎无法命中。</li>
 * </ol>
 *
 * <p>时间判定用 {@link MailMessage#receivedAt()}（INTERNALDATE），**不用 Date 头**，
 * 且与归档同源，避免"11 月筛出来的邮件落到 10 月文件夹"（03 §3.1）。
 */
public final class MailFilter {

    private final List<String> senders;
    private final List<String> keywords;
    private final Long from;
    private final Long to;

    public MailFilter(FilterCriteria criteria) {
        FilterCriteria c = criteria == null ? FilterCriteria.all() : criteria;
        this.senders = c.senders().stream().map(s -> s.toLowerCase(Locale.ROOT)).toList();
        this.keywords = c.keywords().stream().map(s -> s.toLowerCase(Locale.ROOT)).toList();
        this.from = c.from();
        this.to = c.to();
    }

    public boolean matches(MailMessage message) {
        return senderMatches(message) && keywordMatches(message) && dateMatches(message);
    }

    private boolean senderMatches(MailMessage message) {
        if (senders.isEmpty()) {
            return true;
        }
        for (String from : message.from()) {
            if (from == null) {
                continue;
            }
            String address = from.trim().toLowerCase(Locale.ROOT);
            if (senders.contains(address)) {
                return true;
            }
        }
        return false;
    }

    private boolean keywordMatches(MailMessage message) {
        if (keywords.isEmpty()) {
            return true;
        }
        String subject = message.subject();
        if (subject == null || subject.isEmpty()) {
            return false;
        }
        String lower = subject.toLowerCase(Locale.ROOT);
        for (String keyword : keywords) {
            if (lower.contains(keyword)) {
                return true;
            }
        }
        return false;
    }

    private boolean dateMatches(MailMessage message) {
        long received = message.receivedAt();
        if (from != null && received < from) {
            return false;
        }
        return to == null || received <= to;
    }

    /** 命中的 PDF 附件（按邮件内序号顺序）。非 PDF 一律忽略（R8）。 */
    public List<MailAttachment> pdfAttachments(MailMessage message) {
        return message.attachments().stream()
                .filter(a -> PdfDetector.isPdf(a.fileName(), a.contentType()))
                .toList();
    }
}
