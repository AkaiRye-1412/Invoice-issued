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
            for (MailAttachment attachment : filter.pdfAttachments(message)) {
                pending.add(new PendingAttachment(message.uid(), message.receivedAt(),
                        attachment.index(), attachment.attachmentId(),
                        attachment.fileName(), attachment.contentType(), attachment.size()));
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
}
