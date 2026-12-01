package com.invoice.grabber.infra.mail;

import java.io.IOException;
import java.util.Locale;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import jakarta.mail.Folder;
import jakarta.mail.Message;
import jakarta.mail.MessagingException;
import jakarta.mail.Multipart;
import jakarta.mail.Part;

/**
 * 按 UID 读取一封邮件的正文纯文本（2026-12-01 用户新增需求的支撑）。
 *
 * <p>只在"邮件没有 PDF 附件"时才调用——有附件的发票走原来的 PDF 解析路径，
 * 没必要为每封邮件多拉一次正文。正文用于识别"发票信息写在正文里、靠下载链接给出"的邮件。
 *
 * <p><b>只读 text/* 部分</b>：跳过所有 disposition=attachment 与二进制 part，
 * 避免把 base64 内嵌图片（有的邮件正文带 1MB 的 base64 logo）也读进来。
 * 读失败一律降级为空串：正文抓取是"补充渠道"，不该因为一封邮件正文坏掉而中止整轮。
 */
public final class MailBodyReader {

    private static final Logger sys = LoggerFactory.getLogger(MailBodyReader.class);
    /** 单封正文上限：防止内嵌超大内容撑爆内存（字符数）。 */
    private static final int MAX_CHARS = 512 * 1024;

    private final MailConnection connection;

    public MailBodyReader(MailConnection connection) {
        this.connection = connection;
    }

    /** 读取正文；任何异常都降级为空串，不抛。 */
    public String read(long mailUid) {
        if (!connection.isOpen()) {
            return "";
        }
        Folder inbox = connection.inbox();
        try {
            Message message = locate(inbox, mailUid);
            if (message == null) {
                return "";
            }
            StringBuilder out = new StringBuilder();
            collect(message, out);
            return out.toString();
        } catch (MessagingException | IOException | RuntimeException e) {
            sys.warn("读取正文失败：uid={} → {}", mailUid, MailErrors.describe(e));
            return "";
        }
    }

    private Message locate(Folder inbox, long mailUid) throws MessagingException {
        if (inbox instanceof org.eclipse.angus.mail.imap.IMAPFolder imap) {
            return imap.getMessageByUID(mailUid);
        }
        throw new MessagingException("收件箱不是 IMAPFolder，无法按 UID 读取正文");
    }

    /** 递归收集 text/* 叶子；跳过附件与二进制部件，正文之间用换行拼接。 */
    private void collect(Part part, StringBuilder out) throws MessagingException, IOException {
        if (out.length() >= MAX_CHARS) {
            return;
        }
        if (part.isMimeType("multipart/*")) {
            Object content = part.getContent();
            if (content instanceof Multipart multipart) {
                for (int i = 0; i < multipart.getCount() && out.length() < MAX_CHARS; i++) {
                    collect(multipart.getBodyPart(i), out);
                }
            }
            return;
        }
        // 跳过显式附件；正文 html 里的 innerText 才是有用的
        String disposition = part.getDisposition();
        if (disposition != null && "attachment".equalsIgnoreCase(disposition)) {
            return;
        }
        if (part.isMimeType("text/plain") || part.isMimeType("text/html")) {
            Object content = part.getContent();
            if (content instanceof String text) {
                out.append(stripHtml(text, part.isMimeType("text/html"))).append('\n');
            }
        }
    }

    /**
     * 轻量去标签：HTML 正文保留可见文本，同时把 {@code <a href="...">} 的 URL 显式保留下来
     * （发票邮件常把 PDF 下载链接放在锚点里，去掉 href 后正文发票就无从下载）。
     *
     * <p>锚点按「按钮文字 URL」的顺序输出（2026-12-01 二轮）：按钮文字（如「PDF发票下载」）
     * 是判断哪个链接才是发票 PDF 的唯一线索，只留 URL 时分不出页头官网链接和下载链接。
     */
    static String stripHtml(String html, boolean isHtml) {
        if (!isHtml) {
            return html;
        }
        // 去掉 style/script 块及其内容，避免 CSS 混进正文
        String cleaned = html.replaceAll("(?is)<(script|style)[^>]*>.*?</\\1>", " ");
        // 锚点：保留按钮文字，紧跟其后放 href（"PDF发票下载 https://..."）。
        // 按钮文字是判断"哪个链接才是发票 PDF"的唯一线索，只留 URL 分不出官网链接和下载链接。
        cleaned = cleaned.replaceAll("(?is)<a\\b[^>]*?href\\s*=\\s*[\"']([^\"']+)[\"'][^>]*>(.*?)</a>",
                " $2 $1 ");
        cleaned = cleaned.replaceAll("(?s)<[^>]*>", " ");
        return cleaned.replace("&nbsp;", " ").replace("&amp;", "&")
                .replace("&lt;", "<").replace("&gt;", ">")
                .replaceAll("[ \\t]+", " ").replaceAll("\\s*\\n\\s*", "\n").trim();
    }
}
