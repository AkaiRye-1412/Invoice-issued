package com.invoice.grabber.service.filter;

import java.util.ArrayList;
import java.util.List;
import java.util.function.BooleanSupplier;
import java.util.function.IntConsumer;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import com.invoice.grabber.infra.mail.HeaderScan;
import com.invoice.grabber.infra.mail.MailAttachment;
import com.invoice.grabber.infra.mail.MailMessage;
import com.invoice.grabber.infra.mail.MailboxReader;
import com.invoice.grabber.infra.mail.ScanWindow;
import com.invoice.grabber.service.parse.InvoiceKeywords;

/**
 * M3 邮件筛选：把"读头部"和"判条件"接起来，产出待下载清单。
 *
 * <p>拆成 {@link MailboxReader}（I/O）+ {@link MailFilter}（纯判定）两层，
 * 是为了让判定规则能在内存邮箱上跑单测——真实收件箱里的边界（时区、无主题、乱码名）
 * 不该靠"连上去试试"来验证。
 *
 * <p>时间窗口交给 {@link ScanWindow}：有日期时服务端 SEARCH 先缩小候选，
 * 本地再做毫秒级精判；没有日期时不缩小（R17 首次扫全部历史）。
 */
public final class MailScanner {

    private static final Logger log = LoggerFactory.getLogger("app.business");

    /** 正文出现这个串就说明是发票（用户 2026-12-01 新规则：内容含发票号码即抓取）。 */
    private static final String INVOICE_NO_HINT = "发票号码";

    /**
     * @param reader    头部读取器（真实 IMAP 或内存 mock）
     * @param criteria  筛选条件；全空 = 全收
     * @param cancelled 中止信号，可为 {@code null}
     * @param scanned   进度回调（累计已扫封数），可为 {@code null}
     */
    public ScanResult scan(MailboxReader reader, FilterCriteria criteria,
            BooleanSupplier cancelled, IntConsumer scanned) {
        FilterCriteria effective = criteria == null ? FilterCriteria.all() : criteria;
        ScanWindow window = ScanWindow.of(effective.from(), effective.to());

        HeaderScan headers = reader.readHeaders(window, cancelled, scanned);
        MailFilter filter = new MailFilter(effective);

        List<PendingAttachment> pending = new ArrayList<>();
        int matched = 0;
        for (MailMessage message : headers.messages()) {
            if (!filter.matches(message)) {
                continue;
            }
            matched++;
            // 命中的关键词供落盘命名用（关键词-日期.pdf）；未命中为 null，落盘保留原附件名
            String nameKeyword = filter.matchedKeyword(message);
            List<MailAttachment> pdfs = filter.pdfAttachments(message);
            if (!pdfs.isEmpty()) {
                for (MailAttachment attachment : pdfs) {
                    pending.add(new PendingAttachment(message.uid(), message.receivedAt(),
                            attachment.index(), attachment.attachmentId(),
                            attachment.fileName(), attachment.contentType(), attachment.size(), nameKeyword));
                }
            } else if (looksLikeInvoiceMail(message)) {
                // 无 PDF 附件：发票信息在正文里（链接下载或文字），交给下载层兜底
                pending.add(PendingAttachment.bodyInvoice(message.uid(), message.receivedAt(), message.bodyText()));
            }
        }

        if (headers.cancelled()) {
            log.info("[扫描中止] 已扫 {} 封，命中 {} 封，PDF {} 个（未处理部分不计失败）",
                    headers.scanned(), matched, pending.size());
        } else {
            log.info("[扫描完成] 扫描 {} 封，命中 {} 封，待下载 PDF {} 个",
                    headers.scanned(), matched, pending.size());
        }
        return new ScanResult(headers.scanned(), matched, pending, headers.cancelled());
    }

    /**
     * 无 PDF 附件的邮件里，哪些还需要抓（2026-12-01 用户新规则）。
     *
     * <p>三个入口，任一命中即算：
     * <ol>
     *   <li>正文含<b>发票号码</b>（如「发票号码：26117000001494765678」）；</li>
     *   <li>正文含<b>雅科贝思</b>（正文里给抬头、发票靠链接下载的常见形态）；</li>
     *   <li>主题含<b>发票类信息</b>（如「您的京东订单【…】电子发票已开具」）——
     *       这类通知邮件正文常只有一句提示，真正的发票在链接里，只能靠主题识别。</li>
     * </ol>
     *
     * <p>前提是正文非空：没有任何正文可解析的邮件（如纯附件邮件被过滤后），
     * 生成正文项也没有内容可提取，只会白跑一次下载。
     */
    static boolean looksLikeInvoiceMail(MailMessage message) {
        String body = message.bodyText();
        if (body == null || body.isBlank()) {
            return false;
        }
        if (body.contains(INVOICE_NO_HINT) || body.contains(InvoiceKeywords.BUYER)) {
            return true;
        }
        return subjectHasInvoiceHint(message.subject());
    }

    /** 主题里出现这些词，就按"可能是发票通知"纳入抓取。 */
    private static final List<String> SUBJECT_INVOICE_HINTS = List.of(
            "发票", "开票", "数电票", "开票通知", "已开具");

    static boolean subjectHasInvoiceHint(String subject) {
        if (subject == null || subject.isBlank()) {
            return false;
        }
        for (String hint : SUBJECT_INVOICE_HINTS) {
            if (subject.contains(hint)) {
                return true;
            }
        }
        return false;
    }
}
