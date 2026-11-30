package com.invoice.grabber.infra.mail;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

import org.eclipse.angus.mail.iap.ConnectionException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import jakarta.mail.Folder;
import jakarta.mail.FolderClosedException;
import jakarta.mail.Message;
import jakarta.mail.MessageRemovedException;
import jakarta.mail.MessagingException;
import jakarta.mail.Multipart;
import jakarta.mail.Part;
import jakarta.mail.StoreClosedException;
import jakarta.mail.internet.ContentType;

/**
 * 真实的附件取回：UID 定位邮件 → 走 Part 树找第 N 个附件 → 只取那一段的字节。
 *
 * <p><b>为什么不用 {@code message.getContent()} 拿整封再挑</b>：那会把整封邮件（含所有附件）
 * 全部拉下来再丢弃，一封带 20MB 附件的邮件要传两次。这里按 IMAP 的 section 语义
 * （{@code BODY.PEEK[2]}）只取目标部件；Jakarta Mail 的 {@code IMAPInputStream} 还会按
 * 16KB 分块取，避免一次性占满内存。
 *
 * <p><b>与 M3 的序号必须同源</b>：这里复用 {@link AttachmentIndex#isAttachment(MimePart)}
 * 判"是不是附件"，遍历顺序同样是深度优先、{@code message/rfc822} 不展开。否则
 * 「扫描时算第 2 个、下载时取第 3 个」会把别的文件存成发票。
 *
 * <p><b>解码</b>：附件通常 base64 编码，{@code getInputStream()} 给的是编码后的文本；
 * 只有 {@code getContent()} 会经过 {@code MimePartDataSource} 按 Content-Transfer-Encoding 解码。
 */
public final class JakartaAttachmentFetcher implements AttachmentFetcher {

    private static final Logger sys = LoggerFactory.getLogger(JakartaAttachmentFetcher.class);

    private final MailConnection connection;

    public JakartaAttachmentFetcher(MailConnection connection) {
        this.connection = connection;
    }

    @Override
    public InputStream open(long mailUid, int attachmentIndex) throws AttachmentFetchException {
        if (attachmentIndex < 1) {
            throw new AttachmentFetchException(AttachmentFetchException.Kind.GONE,
                    "附件序号非法：" + attachmentIndex);
        }
        if (!connection.isOpen()) {
            throw new AttachmentFetchException(AttachmentFetchException.Kind.CONNECTION_LOST,
                    "连接已失效，无法下载附件");
        }
        Folder inbox = connection.inbox();
        try {
            Message message = locate(inbox, mailUid);
            if (message == null) {
                // 扫描到下载之间被删/移到别的文件夹，属正常情况，不该拖垮整轮
                throw new AttachmentFetchException(AttachmentFetchException.Kind.GONE,
                        "邮件已不在收件箱中");
            }
            List<Part> attachments = attachmentParts(message);
            if (attachmentIndex > attachments.size()) {
                throw new AttachmentFetchException(AttachmentFetchException.Kind.GONE,
                        "附件在邮件中已不存在（扫描到 " + attachments.size() + " 个，请求第 "
                                + attachmentIndex + " 个）");
            }
            return decodedStream(attachments.get(attachmentIndex - 1));
        } catch (MessagingException | IOException e) {
            throw classify(e, mailUid, attachmentIndex);
        }
    }

    /** 按 UID 取邮件。只发 {@code UID FETCH <uid> (UID)}，不拉任何正文。 */
    private Message locate(Folder inbox, long mailUid) throws MessagingException {
        if (inbox instanceof org.eclipse.angus.mail.imap.IMAPFolder imap) {
            return imap.getMessageByUID(mailUid);
        }
        // 连接层固定打开 IMAP 收件箱，走到这里说明装配出了问题：宁可报错也不猜序号
        throw new MessagingException("收件箱不是 IMAPFolder，无法按 UID 定位邮件");
    }

    /** 邮件里所有"算附件"的 Part，顺序与 M3 的编号完全一致。 */
    private List<Part> attachmentParts(Part root) throws MessagingException, IOException {
        List<Part> out = new ArrayList<>();
        for (Part leaf : leaves(root)) {
            if (AttachmentIndex.isAttachment(describe(leaf))) {
                out.add(leaf);
            }
        }
        return out;
    }

    /** 深度优先展开叶子；{@code multipart/*} 递归，{@code message/rfc822} 当作一个叶子（不展开）。 */
    private List<Part> leaves(Part part) throws MessagingException, IOException {
        List<Part> out = new ArrayList<>();
        collect(part, out);
        return out;
    }

    private void collect(Part part, List<Part> out) throws MessagingException, IOException {
        String base = baseType(part.getContentType());
        if (base.startsWith("multipart/")) {
            Object content = part.getContent();
            if (content instanceof Multipart multipart) {
                for (int i = 0; i < multipart.getCount(); i++) {
                    collect(multipart.getBodyPart(i), out);
                }
                return;
            }
            // Content-Type 说是 multipart 但内容不是：按叶子处理，让上层记单条失败而不是整轮崩
        }
        out.add(part);
    }

    /**
     * 取解码后的字节流。
     *
     * <p>{@code application/pdf} 这类没有注册 DataContentHandler 的类型，{@code getContent()}
     * 返回的正是"已按 CTE 解码"的 {@link InputStream}；{@code message/rfc822} 返回嵌套
     * {@link Message}，按原样序列化（它本身就是一个附件）。
     */
    private InputStream decodedStream(Part part) throws MessagingException, IOException {
        Object content = part.getContent();
        if (content instanceof InputStream stream) {
            return stream;
        }
        if (content instanceof Message nested) {
            ByteArrayOutputStream buffer = new ByteArrayOutputStream();
            nested.writeTo(buffer);
            return new ByteArrayInputStream(buffer.toByteArray());
        }
        if (content instanceof Multipart) {
            throw new MessagingException("附件部件意外是 multipart，无法作为单个文件保存");
        }
        // text/* 会返回 String；附件不该走到这里，保底转为 UTF-8 字节
        return new ByteArrayInputStream(String.valueOf(content).getBytes(java.nio.charset.StandardCharsets.UTF_8));
    }

    // ---------------------------------------------------------------- 异常归口

    /**
     * 区分"连接死了"和"这个附件取不到"。
     *
     * <p>{@code IMAPInputStream} 会把 {@code MessagingException} 包成 {@code IOException}，
     * 所以要看整条 cause 链，不能只看最外层类型。
     */
    private AttachmentFetchException classify(Exception e, long uid, int index) {
        if (isConnectionLost(e)) {
            sys.warn("下载附件时连接失效：uid={} 序号={} → {}", uid, index, MailErrors.describe(e));
            return new AttachmentFetchException(AttachmentFetchException.Kind.CONNECTION_LOST,
                    "连接已断开，本轮中止", e);
        }
        if (containsCause(e, MessageRemovedException.class)) {
            return new AttachmentFetchException(AttachmentFetchException.Kind.GONE, "邮件已被删除", e);
        }
        sys.warn("附件下载失败：uid={} 序号={} → {}", uid, index, MailErrors.describe(e));
        return new AttachmentFetchException(AttachmentFetchException.Kind.FAILED,
                "读取附件失败：" + shortReason(e), e);
    }

    /** 连接是否已失效（供下载层在拷贝字节时判 {@code IOException} 的性质）。 */
    public static boolean isConnectionLost(Throwable e) {
        return containsCause(e, FolderClosedException.class)
                || containsCause(e, StoreClosedException.class)
                || containsCause(e, ConnectionException.class);
    }

    static boolean containsCause(Throwable e, Class<? extends Throwable> type) {
        Throwable cursor = e;
        int depth = 0;
        while (cursor != null && depth++ < 10) {
            if (type.isInstance(cursor)) {
                return true;
            }
            cursor = cursor.getCause();
        }
        return false;
    }

    private static String shortReason(Throwable e) {
        String message = e.getMessage();
        return message == null || message.isBlank() ? e.getClass().getSimpleName() : message;
    }

    // -------------------------------------------------------------- 归一化

    static MimePart describe(Part part) throws MessagingException {
        return new MimePart(
                part.getDisposition() == null ? null : part.getDisposition().toLowerCase(Locale.ROOT),
                part.getFileName(),
                baseType(part.getContentType()),
                Math.max(part.getSize(), 0));
    }

    /** {@code application/pdf; name="a.pdf"} → {@code application/pdf}。 */
    static String baseType(String contentType) {
        if (contentType == null || contentType.isBlank()) {
            return "application/octet-stream";
        }
        try {
            return new ContentType(contentType).getBaseType().toLowerCase(Locale.ROOT);
        } catch (MessagingException e) {
            int semicolon = contentType.indexOf(';');
            String raw = semicolon < 0 ? contentType : contentType.substring(0, semicolon);
            return raw.trim().toLowerCase(Locale.ROOT);
        }
    }
}
