package com.invoice.grabber.infra.mail;

import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.function.BooleanSupplier;
import java.util.function.IntConsumer;

import org.eclipse.angus.mail.iap.Response;
import org.eclipse.angus.mail.imap.IMAPFolder;
import org.eclipse.angus.mail.imap.protocol.BODYSTRUCTURE;
import org.eclipse.angus.mail.imap.protocol.ENVELOPE;
import org.eclipse.angus.mail.imap.protocol.FetchResponse;
import org.eclipse.angus.mail.imap.protocol.INTERNALDATE;
import org.eclipse.angus.mail.imap.protocol.MessageSet;
import org.eclipse.angus.mail.imap.protocol.UID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import jakarta.mail.Folder;
import jakarta.mail.Message;
import jakarta.mail.MessagingException;
import jakarta.mail.internet.InternetAddress;
import jakarta.mail.internet.MimeUtility;
import jakarta.mail.search.AndTerm;
import jakarta.mail.search.ComparisonTerm;
import jakarta.mail.search.ReceivedDateTerm;
import jakarta.mail.search.SearchTerm;

/**
 * IMAP 头部扫描实现（M3）。
 *
 * <p><b>只取头部、不取正文</b>是本类的核心约束。Jakarta Mail 的高层 API
 * （{@code getContent()}）为了拿附件列表会顺带把整封邮件（含附件字节）拉下来，
 * 首次全量扫描上千封时代价不可接受。所以这里直接下发一条
 * {@code FETCH n:m (UID INTERNALDATE ENVELOPE BODYSTRUCTURE)}：
 * <ul>
 *   <li>{@code ENVELOPE} —— 发件人、主题；</li>
 *   <li>{@code INTERNALDATE} —— **到达时间**（不是 Date 头，见 03 §3.1）；</li>
 *   <li>{@code BODYSTRUCTURE} —— 附件树（文件名/类型/大小），**不含字节**；</li>
 *   <li>三者与 {@code UID} 在同一条响应里返回，因此不会出现"用 A 次响应的序号去配 B 次响应的 UID"。</li>
 * </ul>
 *
 * <p><b>两段式筛选</b>：有日期范围时先用服务端 {@code SEARCH SINCE/BEFORE} 缩小候选
 * （日粒度，向两侧放宽 1–2 天兜时区），再在本地按毫秒精判；无日期范围时才全量遍历。
 */
public final class JakartaMailboxReader implements MailboxReader {

    private static final Logger sys = LoggerFactory.getLogger(JakartaMailboxReader.class);

    /** 单条 FETCH 的封数上限：太大则单次响应体过大，太小则往返次数过多。 */
    static final int BATCH_SIZE = 50;

    private final MailConnection connection;
    private final ZoneId zone;
    private final MailBodyReader bodyReader;

    public JakartaMailboxReader(MailConnection connection) {
        this(connection, ZoneId.systemDefault());
    }

    JakartaMailboxReader(MailConnection connection, ZoneId zone) {
        this(connection, zone, new MailBodyReader(connection));
    }

    JakartaMailboxReader(MailConnection connection, ZoneId zone, MailBodyReader bodyReader) {
        this.connection = connection;
        this.zone = zone;
        this.bodyReader = bodyReader;
    }

    @Override
    public HeaderScan readHeaders(ScanWindow window, BooleanSupplier cancelled, IntConsumer scanned) {
        if (!connection.isOpen()) {
            throw MailErrors.unreachable(new MessagingException("连接已失效，无法扫描"));
        }
        Folder inbox = connection.inbox();
        if (!(inbox instanceof IMAPFolder imap)) {
            throw new IllegalStateException("收件箱不是 IMAPFolder，无法批量取头部");
        }
        try {
            List<Integer> seqnums = candidates(imap, window == null ? ScanWindow.ALL : window);
            sys.info("扫描范围：候选 {} 封（{}）", seqnums.size(),
                    window == null || window.unbounded() ? "不限时间" : "已按日期缩小");

            List<MailMessage> messages = new ArrayList<>();
            int done = 0;
            for (int i = 0; i < seqnums.size(); i += BATCH_SIZE) {
                if (cancelled != null && cancelled.getAsBoolean()) {
                    sys.info("扫描被中止：已扫 {} / {}", done, seqnums.size());
                    if (scanned != null) {
                        scanned.accept(done);
                    }
                    return new HeaderScan(messages, done, true);
                }
                int end = Math.min(i + BATCH_SIZE, seqnums.size());
                messages.addAll(fetch(imap, seqnums.subList(i, end)));
                done = end;
                if (scanned != null) {
                    scanned.accept(done);
                }
            }
            // 按需补读正文：只有"没有任何附件"的邮件才读。这类邮件无 PDF 可解析，
            // 正文可能是"靠下载链接给的发票"（2026-12-01 需求）。有附件的邮件跳过，
            // 避免为每封发票多拉一次 BODY，控制全量扫描的开销。
            for (int i = 0; i < messages.size(); i++) {
                if (cancelled != null && cancelled.getAsBoolean()) {
                    return new HeaderScan(messages, done, true);
                }
                MailMessage m = messages.get(i);
                if (!hasPdfAttachment(m)) {
                    messages.set(i, m.withBody(bodyReader.read(m.uid())));
                }
            }
            return new HeaderScan(messages, done, false);
        } catch (MessagingException e) {
            // 扫描阶段的异常一律是连接级失效（3002），不冒充 3001（04 §2.3）
            throw MailErrors.translate(e, false);
        }
    }

    /** 附件里是否有 PDF（按文件名后缀或 contentType 判定，与 PdfDetector 口径一致）。 */
    private static boolean hasPdfAttachment(MailMessage message) {
        for (com.invoice.grabber.infra.mail.MailAttachment a : message.attachments()) {
            String name = a.fileName() == null ? "" : a.fileName().toLowerCase(Locale.ROOT);
            String type = a.contentType() == null ? "" : a.contentType().toLowerCase(Locale.ROOT);
            if (name.endsWith(".pdf") || type.contains("pdf")) {
                return true;
            }
        }
        return false;
    }

    // ------------------------------------------------------------- 候选集合

    private List<Integer> candidates(IMAPFolder folder, ScanWindow window) throws MessagingException {
        if (window.unbounded()) {
            int count = folder.getMessageCount();
            List<Integer> all = new ArrayList<>(count);
            for (int i = 1; i <= count; i++) {
                all.add(i);
            }
            return all;
        }
        Message[] found = folder.search(searchTerm(window));
        List<Integer> seqnums = new ArrayList<>(found.length);
        for (Message m : found) {
            seqnums.add(m.getMessageNumber());
        }
        seqnums.sort(null);
        return seqnums;
    }

    /** 构造服务端搜索条件；日期已向两侧放宽（{@link ScanWindow}），只用于缩小候选。 */
    SearchTerm searchTerm(ScanWindow window) {
        Date since = window.searchSince(zone);
        Date before = window.searchBefore(zone);
        if (since != null && before != null) {
            return new AndTerm(new ReceivedDateTerm(ComparisonTerm.GE, since),
                    new ReceivedDateTerm(ComparisonTerm.LT, before));
        }
        if (since != null) {
            return new ReceivedDateTerm(ComparisonTerm.GE, since);
        }
        return new ReceivedDateTerm(ComparisonTerm.LT, before);
    }

    // --------------------------------------------------------------- 取头部

    private List<MailMessage> fetch(IMAPFolder folder, List<Integer> seqnums) throws MessagingException {
        int[] numbers = seqnums.stream().mapToInt(Integer::intValue).toArray();
        MessageSet[] sets = MessageSet.createMessageSets(numbers);
        List<MailMessage> rows = new ArrayList<>(numbers.length);
        folder.doCommand(protocol -> {
            Response[] responses = protocol.fetch(sets, "UID INTERNALDATE ENVELOPE BODYSTRUCTURE");
            for (Response response : responses) {
                if (!(response instanceof FetchResponse fetched)) {
                    continue;
                }
                MailMessage message = toMessage(fetched);
                if (message != null) {
                    rows.add(message);
                }
            }
            return null;
        });
        if (rows.size() < numbers.length) {
            // 服务端可能因为并发删除少返回几条；不影响正确性，但记一笔便于排查"少扫了几封"
            sys.debug("本批期望 {} 封，实际返回 {} 封", numbers.length, rows.size());
        }
        return rows;
    }

    /** 包可见静态：单测用 `new FetchResponse(new IMAPResponse("* 1 FETCH (...)"))` 直接验证解析口径。 */
    static MailMessage toMessage(FetchResponse fetched) {
        UID uid = fetched.getItem(UID.class);
        if (uid == null) {
            // 没有 UID 就无法参与去重，直接丢弃（不该发生：同一条 FETCH 里就要了 UID）
            sys.warn("FETCH 响应缺少 UID，跳过该封");
            return null;
        }
        INTERNALDATE received = fetched.getItem(INTERNALDATE.class);
        ENVELOPE envelope = fetched.getItem(ENVELOPE.class);
        BODYSTRUCTURE structure = fetched.getItem(BODYSTRUCTURE.class);
        if (structure == null) {
            sys.warn("邮件 uid={} 未返回 BODYSTRUCTURE，按无附件处理", uid.uid);
        }
        return new MailMessage(
                uid.uid,
                received == null || received.getDate() == null ? 0L : received.getDate().getTime(),
                addresses(envelope),
                subject(envelope),
                AttachmentIndex.index(leaves(structure)));
    }

    private static List<String> addresses(ENVELOPE envelope) {
        if (envelope == null || envelope.from == null) {
            return List.of();
        }
        List<String> out = new ArrayList<>(envelope.from.length);
        for (InternetAddress address : envelope.from) {
            if (address == null) {
                continue;
            }
            String addr = address.getAddress();
            if (addr != null && !addr.isBlank()) {
                out.add(addr);
            }
        }
        return out;
    }

    private static String subject(ENVELOPE envelope) {
        if (envelope == null || envelope.subject == null) {
            return null;
        }
        try {
            // 与 IMAPMessage 内部一致：先 unfold 再解 RFC 2047
            return MimeUtility.decodeText(MimeUtility.unfold(envelope.subject));
        } catch (Exception e) {
            return envelope.subject;
        }
    }

    // ---------------------------------------------------------- BODYSTRUCTURE

    /** 把 BODYSTRUCTURE 树按自然顺序展开成叶子（multipart 递归，message/rfc822 不展开）。 */
    static List<MimePart> leaves(BODYSTRUCTURE structure) {
        List<MimePart> out = new ArrayList<>();
        collect(structure, out);
        return out;
    }

    private static void collect(BODYSTRUCTURE part, List<MimePart> out) {
        if (part == null) {
            return;
        }
        boolean container = "MULTIPART".equalsIgnoreCase(part.type) && part.bodies != null;
        if (container) {
            for (BODYSTRUCTURE child : part.bodies) {
                collect(child, out);
            }
            return;
        }
        out.add(new MimePart(disposition(part), fileName(part), contentType(part), Math.max(part.size, 0)));
    }

    private static String disposition(BODYSTRUCTURE part) {
        return part.disposition == null ? null : part.disposition.toLowerCase(Locale.ROOT);
    }

    private static String fileName(BODYSTRUCTURE part) {
        String name = null;
        if (part.dParams != null) {
            name = part.dParams.get("filename");
        }
        if (name == null && part.cParams != null) {
            name = part.cParams.get("name");
        }
        if (name == null || name.isBlank()) {
            return null;
        }
        try {
            // RFC 2231 已由 ParameterList 解码，这里兜 RFC 2047 的编码字
            return MimeUtility.decodeText(name);
        } catch (Exception e) {
            return name;
        }
    }

    private static String contentType(BODYSTRUCTURE part) {
        String type = part.type == null ? "application" : part.type;
        String subtype = part.subtype == null ? "octet-stream" : part.subtype;
        return (type + "/" + subtype).toLowerCase(Locale.ROOT);
    }
}
