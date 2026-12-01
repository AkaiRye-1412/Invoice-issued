package com.invoice.grabber.service.download;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Path;
import java.util.List;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import com.invoice.grabber.infra.mail.AttachmentFetchException;
import com.invoice.grabber.infra.mail.AttachmentFetcher;
import com.invoice.grabber.infra.mail.JakartaAttachmentFetcher;
import com.invoice.grabber.infra.mail.MailErrors;
import com.invoice.grabber.service.filter.PdfDetector;
import com.invoice.grabber.service.filter.PendingAttachment;
import com.invoice.grabber.service.parse.InvoiceBodyResolver;
import com.invoice.grabber.service.parse.InvoiceInfo;
import com.invoice.grabber.service.parse.InvoiceParser;
import com.invoice.grabber.service.parse.ZipInvoiceExtractor;
import com.invoice.grabber.service.save.FileSaver;
import com.invoice.grabber.service.save.InvoiceFileName;
import com.invoice.grabber.service.save.SaveOutcome;

/**
 * M4 附件下载：按清单逐个取回 PDF 并交给 {@link FileSaver} 落盘。
 *
 * <p>三条纪律（01 §二 M4）：
 * <ol>
 *   <li><b>单条失败不拖垮整轮</b>（R16）：取不到某个附件就记一条失败、继续下一个，失败的
 *       不写记录，下轮自动重试。</li>
 *   <li><b>连接失效才中止</b>（R20）：底层连接死了继续循环毫无意义，只会对着死连接逐个超时；
 *       这时抛 {@code 3002} 让编排层走 {@code aborted}。</li>
 *   <li><b>中止检查点在每个附件开始前</b>，正在传的那个不打断——否则会留下半截文件与
 *       "不知道算不算成功"的记录（2026-11-30 二轮确认）。</li>
 * </ol>
 *
 * <p>本类不查库：跳过项由编排层在调用前用 {@code grab_record} 判掉（M6）。唯一在这里做的一层
 * 判断是"同名同大小即同一份内容"（{@link FileSaver#saveOrReuse}）——它只看磁盘，不需要数据库，
 * 用来挡住"同一张发票被重复投递、UID 却不同"的情况（这类按 UID 去重判不出来）。
 */
public final class AttachmentDownloader {

    private static final Logger log = LoggerFactory.getLogger("app.business");

    private final AttachmentFetcher fetcher;
    private final FileSaver saver;
    private final InvoiceParser parser;
    private final InvoiceBodyResolver bodyResolver;
    /** 压缩包附件取件（票根 ETC 等：包内只取 PDF）。无状态，直接内部持有。 */
    private final ZipInvoiceExtractor zipExtractor = new ZipInvoiceExtractor();

    /**
     * 本轮已见过的发票号码 → 已有文件相对路径（跨邮件去重，2026-12-01 用户新规则）。
     *
     * <p>起手是"历史已抓过的号码"（编排层从 {@code grab_record} 读来），下载过程中把新落盘的
     * 号码加进来——这样同一轮里两张不同邮件的同一张发票也只留第一份。
     * 值保留已有文件路径，命中重复时回传给编排层写记录（下次不必再下载）。
     */
    private final java.util.Map<String, String> seenInvoiceNos = new java.util.HashMap<>();

    public AttachmentDownloader(AttachmentFetcher fetcher, FileSaver saver) {
        this(fetcher, saver, new InvoiceParser(), new InvoiceBodyResolver());
    }

    public AttachmentDownloader(AttachmentFetcher fetcher, FileSaver saver, InvoiceParser parser) {
        this(fetcher, saver, parser, new InvoiceBodyResolver());
    }

    public AttachmentDownloader(AttachmentFetcher fetcher, FileSaver saver, InvoiceParser parser,
            InvoiceBodyResolver bodyResolver) {
        this.fetcher = fetcher;
        this.saver = saver;
        this.parser = parser;
        this.bodyResolver = bodyResolver;
    }

    /**
     * 逐个下载。
     *
     * @param items     待下载清单（已排除"本地已有记录"的跳过项）
     * @param root      保存根目录
     * @param cancelled 中止信号，每个附件开始前检查一次
     * @param onResult  每条结果回调（编排层用它推送进度与计数），可为 {@code null}
     */
    public DownloadSummary run(List<PendingAttachment> items, Path root, BooleanSupplier cancelled,
            Consumer<DownloadResult> onResult) {
        return run(items, root, cancelled, onResult, java.util.Map.of());
    }

    /**
     * 逐个下载，并按发票号码去重。
     *
     * @param knownInvoiceNos 本地已抓过的发票号码 → 已有文件相对路径；本轮新落盘的号码会自动并入
     */
    public DownloadSummary run(List<PendingAttachment> items, Path root, BooleanSupplier cancelled,
            Consumer<DownloadResult> onResult, java.util.Map<String, String> knownInvoiceNos) {
        saver.beginRun();
        seenInvoiceNos.clear();
        if (knownInvoiceNos != null) {
            for (java.util.Map.Entry<String, String> entry : knownInvoiceNos.entrySet()) {
                if (entry.getKey() != null && !entry.getKey().isBlank()) {
                    seenInvoiceNos.put(entry.getKey().trim(), entry.getValue());
                }
            }
        }
        int ok = 0;
        int duplicate = 0;
        int filtered = 0;
        int failed = 0;
        int processed = 0;
        boolean stopped = false;

        for (PendingAttachment item : items) {
            if (cancelled != null && cancelled.getAsBoolean()) {
                stopped = true;
                break;
            }
            DownloadResult result = downloadOne(item, root);
            processed++;
            if (result.filtered()) {
                filtered++;
            } else if (!result.success()) {
                failed++;
            } else if (result.duplicate()) {
                duplicate++;
            } else {
                ok++;
            }
            if (onResult != null) {
                onResult.accept(result);
            }
        }

        if (stopped) {
            log.info("[下载中止] 已处理 {} / {}（未处理的不计失败）", processed, items.size());
        } else {
            log.info("[下载完成] 成功 {}，内容重复 {}，内容不符过滤 {}，失败 {}",
                    ok, duplicate, filtered, failed);
        }
        return new DownloadSummary(ok, duplicate, failed, processed, stopped);
    }

    /**
     * 下载单个附件。
     *
     * @throws com.invoice.grabber.common.BizException 连接已失效时抛 {@code 3002}（本轮必须中止）
     */
    public DownloadResult downloadOne(PendingAttachment item, Path root) {
        String display = displayName(item);
        // 传给 DownloadResult 的名字：正文项不能把整段正文塞进去，用一个稳定的短名
        String resultName = item.isBodyInvoice() ? "邮件正文发票" : item.fileName();
        try {
            // 必须先拿到完整字节：内容筛选与命名都依赖 PDF 全文，解析完再决定要不要落盘。
            // 正文发票项没有真实附件，只能从邮件正文里的下载链接取真实 PDF；
            // 取不到就按"不是发票"跳过——2026-12-01 二轮确认：不再把正文文字渲染成自制 PDF。
            final byte[] bytes;
            String sourceName = item.fileName();
            if (item.isBodyInvoice()) {
                try {
                    bytes = bodyResolver.resolve(item.fileName());
                } catch (IOException noPdf) {
                    log.info("[过滤] {} → 正文里没拿到真实的发票 PDF：{}，不保存", display, noPdf.getMessage());
                    return DownloadResult.filtered(item.mailUid(), item.attachmentId(), resultName,
                            "邮件正文没有可下载的发票 PDF");
                }
            } else {
                byte[] fetched;
                try (InputStream in = fetcher.open(item.mailUid(), item.index())) {
                    fetched = in.readAllBytes();
                }
                // 压缩包附件（票根 ETC 等）：包内是 XML + PDF + OFD，只取 PDF
                if (PdfDetector.isZip(item.fileName(), item.contentType())
                        || ZipInvoiceExtractor.looksLikeZip(fetched)) {
                    try {
                        ZipInvoiceExtractor.Extracted extracted = zipExtractor.extract(fetched);
                        fetched = extracted.pdf();
                        sourceName = extracted.entryName();
                        log.info("[解压] {} → 包内 PDF {}（{} 字节）", display, sourceName, fetched.length);
                    } catch (IOException badZip) {
                        log.info("[过滤] {} → {}，不保存", display, badZip.getMessage());
                        return DownloadResult.filtered(item.mailUid(), item.attachmentId(), resultName,
                                "压缩包里没有可用的发票 PDF");
                    }
                }
                bytes = fetched;
            }
            InvoiceInfo info;
            try {
                info = parser.parse(bytes);
            } catch (IOException parseError) {
                // 坏 PDF / 加密 / 无文字层：内容无法判定，按用户"保留并兜底命名"处理，
                // 不当成失败重试（坏文件重试一万轮也是坏文件）
                log.warn("[解析失败] {} → 按兜底名保留：{}", display, parseError.getMessage());
                info = new InvoiceInfo("", true, null, null);
            }

            if (info.shouldSkip()) {
                String reason = info.skipReason() != null && !info.skipReason().isBlank()
                        ? info.skipReason()
                        : "内容既无发票号码，也无「" + InvoiceParser.BUYER_KEYWORD + "」";
                log.info("[过滤] {} → {}，不保存", display, reason);
                return DownloadResult.filtered(item.mailUid(), item.attachmentId(), resultName, reason);
            }

            // 发票号码去重（2026-12-01 用户新规则）：不同邮件里的同一张发票只留第一份
            String invoiceNo = info.invoiceNo();
            if (invoiceNo != null && seenInvoiceNos.containsKey(invoiceNo)) {
                String existing = seenInvoiceNos.get(invoiceNo);
                log.info("[跳过] {} → 发票号码 {} 已抓过（{}），不重复保存", display, invoiceNo, existing);
                return DownloadResult.duplicate(item.mailUid(), item.attachmentId(), resultName,
                        existing, 0, invoiceNo, "发票号码 " + invoiceNo + " 已抓取过");
            }

            String fallbackName = item.isBodyInvoice() ? "邮件正文发票" : sourceName;
            String saveName = InvoiceFileName.ofInvoice(info, item.receivedAt(), fallbackName);
            SaveOutcome saved = saver.saveOrReuse(root, item.receivedAt(), saveName, item.index(),
                    new ByteArrayInputStream(bytes));
            // 落盘（或确认内容已在盘上）之后才登记号码：写失败了不能占住这个号码
            if (invoiceNo != null) {
                seenInvoiceNos.put(invoiceNo, saved.file().relativePath());
            }
            if (saved.duplicate()) {
                // 同一份发票被重复投递：内容已在盘上，不写新文件，但记录照写（避免下轮又下一遍）
                log.info("[跳过] {} → 本地已有同名同大小文件 {}", display, saved.file().relativePath());
                return DownloadResult.duplicate(item.mailUid(), item.attachmentId(), resultName,
                        saved.file().relativePath(), saved.file().size(), invoiceNo, null);
            }
            log.info("[成功] {} → 已保存 {}", display, saved.file().relativePath());
            return DownloadResult.ok(item.mailUid(), item.attachmentId(), resultName,
                    saved.file().relativePath(), saved.file().size(), invoiceNo);
        } catch (AttachmentFetchException e) {
            if (e.kind() == AttachmentFetchException.Kind.CONNECTION_LOST) {
                // 连接死了：继续下一个只会逐个超时，交给编排层中止本轮
                throw MailErrors.unreachable(e);
            }
            log.warn("[失败] {} → {}，下轮自动重试", display, e.getMessage());
            return DownloadResult.failed(item.mailUid(), item.attachmentId(), resultName, e.getMessage());
        } catch (IOException e) {
            if (JakartaAttachmentFetcher.isConnectionLost(e)) {
                throw MailErrors.unreachable(e);
            }
            // 磁盘满、目录被拔走、权限变化等：只影响这一个文件
            String reason = e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage();
            log.warn("[失败] {} → 写入失败：{}，下轮自动重试", display, reason);
            return DownloadResult.failed(item.mailUid(), item.attachmentId(), resultName,
                    "写入文件失败：" + reason);
        }
    }

    private static String displayName(PendingAttachment item) {
        if (item.isBodyInvoice()) {
            return "邮件正文发票（uid=" + item.mailUid() + "）";
        }
        return item.fileName() == null || item.fileName().isBlank()
                ? "附件" + item.index() + "（无文件名）"
                : item.fileName();
    }
}
