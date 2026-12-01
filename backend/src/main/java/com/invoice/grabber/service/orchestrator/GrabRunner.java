package com.invoice.grabber.service.orchestrator;

import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.function.BooleanSupplier;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import com.invoice.grabber.common.BizException;
import com.invoice.grabber.infra.mail.JakartaAttachmentFetcher;
import com.invoice.grabber.infra.mail.JakartaMailboxReader;
import com.invoice.grabber.infra.mail.MailConnection;
import com.invoice.grabber.infra.mail.MailConnector;
import com.invoice.grabber.infra.mail.MailEndpoint;
import com.invoice.grabber.service.config.GrabSettings;
import com.invoice.grabber.service.config.DirectoryProbe;
import com.invoice.grabber.service.download.AttachmentDownloader;
import com.invoice.grabber.service.download.DownloadResult;
import com.invoice.grabber.service.download.DownloadSummary;
import com.invoice.grabber.service.filter.MailScanner;
import com.invoice.grabber.service.filter.PendingAttachment;
import com.invoice.grabber.service.filter.ScanResult;
import com.invoice.grabber.service.parse.InvoiceParser;
import com.invoice.grabber.service.save.FileSaver;

/**
 * 一轮真实抓取的执行体：预检 → 连接 → 扫描 → 去重 → 下载 → 逐条写记录。
 *
 * <p>与 {@link GrabOrchestrator} 的分工：本类只管"按顺序把六个模块串起来"，不持有状态机、
 * 不认识 SSE、不认识 Spring。状态展示、互斥、汇总收尾都在编排器那边。这样这条最容易出错的
 * 串联逻辑可以在假 IMAP + 内存记录库上直接跑单测。
 *
 * <p><b>去重只在这一次</b>（02 §3.1 DB-31）：扫描产出清单后，用 {@code (save_dir, folder)}
 * 一次取回"记录 + 文件路径"，在内存里判；下载循环里不再碰数据库。
 * 判"已抓过"要同时满足**有记录**且**文件还在盘上**——用户清空目录后必须能重新抓到，
 * 只认记录会让界面永远显示"跳过 N / 成功 0"。
 *
 * <p><b>中止语义</b>（R22）：信号在每个阶段边界检查一次（预检后、连接后、扫描后、每个附件前），
 * 正在处理的不打断；未处理的既不写记录也不计失败。
 *
 * <p><b>失败语义</b>（R16 / R20）：单个附件失败只记一条、继续下一个；连接失效则中止整轮。
 */
public final class GrabRunner {

    private static final Logger sys = LoggerFactory.getLogger(GrabRunner.class);
    private static final Logger log = LoggerFactory.getLogger("app.business");

    private final MailConnector connector;
    private final GrabRecordStore store;
    private final MailScanner scanner = new MailScanner();
    private final InvoiceParser parser;

    public GrabRunner(MailConnector connector, GrabRecordStore store) {
        this(connector, store, new InvoiceParser());
    }

    /** 测试可注入 stub parser，隔离 PDF 解析行为。 */
    public GrabRunner(MailConnector connector, GrabRecordStore store, InvoiceParser parser) {
        this.connector = connector;
        this.store = store;
        this.parser = parser;
    }

    /**
     * 执行一轮。
     *
     * <p>本方法不抛异常：所有失败都收敛成 {@link GrabResult}，避免编排器里散落 try/catch。
     * 回调 {@code listener} 可能为 {@code null}（测试用）。
     */
    public GrabResult run(GrabSettings settings, BooleanSupplier cancelled, GrabListener listener) {
        GrabListener out = listener == null ? NoopListener.INSTANCE : listener;
        Counters c = new Counters();

        // ---------- 1. 预检：保存目录必须存在、可写 ----------
        out.onStage(GrabState.PRECHECK);
        String saveDir = settings.saveDir() == null ? "" : settings.saveDir().trim();
        if (saveDir.isEmpty()) {
            return abort(RunOutcome.PRECHECK_FAIL, "保存目录未设置，请先在配置中填写", c);
        }
        try {
            DirectoryProbe.requireWritable(saveDir);
        } catch (BizException e) {
            return abort(RunOutcome.PRECHECK_FAIL, e.getMessage(), c);
        }
        if (isCancelled(cancelled)) {
            return abort(RunOutcome.USER_STOPPED, null, c);
        }

        // ---------- 2. 连接 ----------
        out.onStage(GrabState.CONNECTING);
        MailConnection connection;
        try {
            connection = connector.connect(settings.credentials());
        } catch (BizException e) {
            return failed(cancelled, e.getMessage(), c);
        } catch (RuntimeException e) {
            sys.error("连接邮箱时出现未预期异常", e);
            return failed(cancelled, "连接邮箱时出错：" + describe(e), c);
        }

        try (MailConnection conn = connection) {
            if (isCancelled(cancelled)) {
                return abort(RunOutcome.USER_STOPPED, null, c);
            }

            // ---------- 3. 扫描筛选（只读头部） ----------
            out.onStage(GrabState.SCANNING);
            ScanResult scan;
            try {
                scan = scanner.scan(new JakartaMailboxReader(conn), settings.criteria(), cancelled, null);
            } catch (BizException e) {
                return failed(cancelled, e.getMessage(), c);
            } catch (RuntimeException e) {
                sys.error("扫描邮件时出现未预期异常", e);
                return failed(cancelled, "扫描邮件时出错：" + describe(e), c);
            }
            if (scan.cancelled() || isCancelled(cancelled)) {
                return abort(RunOutcome.USER_STOPPED, null, c);
            }
            if (scan.nothingToDownload()) {
                out.onLog("info", "[结果] 收件箱里没有符合条件的 PDF 发票");
                return GrabResult.completed(0, 0, 0, 0, 0);
            }

            // ---------- 4. 批量去重（唯一一次查库） ----------
            List<PendingAttachment> pending = new ArrayList<>();
            int skip = 0;
            try {
                // 记录只说明"曾经抓过"：文件可能已被用户删掉，那种情况必须重抓，
                // 否则目录被清空后每轮都是"跳过 N / 成功 0"，看着像程序坏了。
                Map<String, String> grabbed = store.grabbedFiles(saveDir, MailEndpoint.INBOX);
                Path root = Path.of(saveDir);
                for (PendingAttachment item : scan.attachments()) {
                    String relative = grabbed.get(GrabRecordStore.keyOf(item.mailUid(), item.attachmentId()));
                    String shown = item.isBodyInvoice()
                            ? "邮件正文发票（uid=" + item.mailUid() + "）"
                            : displayName(item.fileName(), item.index());
                    if (relative != null && exists(root, relative)) {
                        skip++;
                        out.onLog("skip", "[跳过] " + shown + " → 本地记录已存在");
                    } else {
                        if (relative != null) {
                            out.onLog("info", "[重抓] " + shown
                                    + " → 记录里记的是 " + relative + "，但文件已不在，重新下载");
                        }
                        pending.add(item);
                    }
                }
            } catch (RuntimeException e) {
                // 查不到"已抓过"就继续下会重复落盘，宁可这轮不下
                sys.error("查询抓取记录失败", e);
                return failed(cancelled, "读取本地抓取记录失败：" + describe(e), c);
            }

            c.total = scan.attachments().size();
            c.skip = skip;
            c.current = skip;

            // ---------- 5. 下载 + 逐条写记录 ----------
            out.onStage(GrabState.DOWNLOADING);
            out.onProgress(c.snapshot());

            AttachmentDownloader downloader = new AttachmentDownloader(
                    new JakartaAttachmentFetcher(conn), new FileSaver(), parser);
            // 跨邮件发票号码去重：只查一次，取"本地已有且文件还在"的号码 → 路径
            Map<String, String> knownInvoiceNos;
            try {
                knownInvoiceNos = existingInvoiceNos(store.grabbedInvoiceNos(saveDir, MailEndpoint.INBOX),
                        Path.of(saveDir));
            } catch (RuntimeException e) {
                // 查不到就当没有：多存一份同名（会被同名判重挡住）比整轮不下更安全
                sys.warn("查询发票号码记录失败，本轮按无历史号码处理", e);
                knownInvoiceNos = Map.of();
            }
            DownloadSummary summary;
            try {
                summary = downloader.run(pending, Path.of(saveDir), cancelled, result -> {
                    c.current++;
                    if (result.filtered()) {
                        // 内容不含目标抬头：不落盘、不写记录，下轮重新判定
                        c.skip++;
                        out.onLog("skip", "[过滤] " + shownName(result)
                                + " → " + result.reason());
                    } else if (!result.success()) {
                        c.fail++;
                        out.onLog("fail", "[失败] " + shownName(result)
                                + " → " + result.reason() + "，下轮自动重试");
                    } else if (result.duplicate()) {
                        // 内容已在盘上：同号（跨邮件）或同名同大小，都没写新文件，所以不算"成功"
                        c.skip++;
                        // 记录也要写：否则下轮它仍不在已抓集合里，会再下一遍（虽然不会再落盘，但白费流量）
                        persist(saveDir, result);
                        String why = result.reason() != null && !result.reason().isBlank()
                                ? result.reason()
                                : "本地已有同名同大小文件，内容重复";
                        out.onLog("skip", "[跳过] " + shownName(result) + " → " + why);
                    } else {
                        c.ok++;
                        if (!persist(saveDir, result)) {
                            out.onLog("info", "[警告] " + shownName(result)
                                    + " 已保存但记录写入失败，下次运行可能重复下载");
                        }
                        out.onLog("ok", "[成功] " + shownName(result)
                                + " → 已保存 " + result.relativePath());
                    }
                    out.onProgress(c.snapshot());
                }, knownInvoiceNos);
            } catch (BizException e) {
                // 连接死了：已成功的照常计数，本轮中止（R20）
                return failed(cancelled, e.getMessage(), c);
            } catch (RuntimeException e) {
                sys.error("下载附件时出现未预期异常", e);
                return failed(cancelled, "下载附件时出错：" + describe(e), c);
            }

            log.info("[本轮下载] 成功 {}，失败 {}，跳过 {}，未处理 {}",
                    c.ok, c.fail, c.skip, Math.max(0, c.total - c.current));
            if (summary.cancelled()) {
                return abort(RunOutcome.USER_STOPPED, null, c);
            }
            return GrabResult.completed(c.ok, c.fail, c.skip, c.total, c.current);
        } catch (RuntimeException e) {
            // close() 不抛异常，能到这里说明是收尾阶段的意外
            sys.error("抓取收尾时出现未预期异常", e);
            return failed(cancelled, "抓取收尾时出错：" + describe(e), c);
        }
    }

    /**
     * 落盘成功后写一条记录；内容重复（复用已有文件）时也写，避免下轮重新下载。
     *
     * <p>失败只降级为一条警告日志，不改变"成功"计数（文件确实已在盘上）。
     */
    private boolean persist(String saveDir, DownloadResult result) {
        String relative = result.relativePath();
        if (relative == null || relative.isBlank()) {
            return false;
        }
        try {
            store.save(new GrabRecord(saveDir, MailEndpoint.INBOX, result.mailUid(), result.attachmentId(),
                    leafName(relative), relative, result.size(), System.currentTimeMillis(),
                    result.invoiceNo()));
            return true;
        } catch (RuntimeException e) {
            sys.warn("写入抓取记录失败：uid={} attachment={}", result.mailUid(), result.attachmentId(), e);
            return false;
        }
    }

    /**
     * 历史发票号码里，哪些"文件还在盘上"。
     *
     * <p>只认文件还在的号码，理由和 {@link #exists} 一样：用户清空目录后必须能重新抓，
     * 否则界面会一直显示"跳过"，目录里却一个文件都没有。
     */
    private static Map<String, String> existingInvoiceNos(Map<String, String> stored, Path root) {
        if (stored == null || stored.isEmpty()) {
            return Map.of();
        }
        Map<String, String> kept = new java.util.HashMap<>(Math.max(16, stored.size() * 2));
        for (Map.Entry<String, String> entry : stored.entrySet()) {
            if (exists(root, entry.getValue())) {
                kept.put(entry.getKey(), entry.getValue());
            }
        }
        return kept;
    }

    // -------------------------------------------------------------- 内部工具

    /** 连接/扫描/下载阶段的失败：用户已点停止就按"手动停止"报，否则按连接失效中止。 */
    private static GrabResult failed(BooleanSupplier cancelled, String message, Counters c) {
        return isCancelled(cancelled)
                ? abort(RunOutcome.USER_STOPPED, null, c)
                : abort(RunOutcome.DISCONNECTED, message, c);
    }

    private static GrabResult abort(RunOutcome outcome, String message, Counters c) {
        return new GrabResult(outcome, c.ok, c.fail, c.skip, c.total, c.current, message);
    }

    private static boolean isCancelled(BooleanSupplier cancelled) {
        return cancelled != null && cancelled.getAsBoolean();
    }

    /**
     * 记录里那个相对路径，文件现在还在不在。
     *
     * <p>路径异常（空、绝对路径、跳出保存目录）一律当"不在"——宁可重下一份，
     * 也不要因为记录里写了别的盘符就把附件永远判成已抓过。
     */
    private static boolean exists(Path root, String relative) {
        if (relative == null || relative.isBlank()) {
            return false;
        }
        try {
            Path normalizedRoot = root.normalize();
            Path file = normalizedRoot.resolve(relative).normalize();
            return file.startsWith(normalizedRoot) && Files.isRegularFile(file);
        } catch (InvalidPathException e) {
            return false;
        }
    }

    private static String displayName(String fileName, int index) {
        if (fileName == null || fileName.isBlank()) {
            return index > 0 ? "附件" + index + "（无文件名）" : "附件（无文件名）";
        }
        return fileName;
    }

    /** 日志里展示的名字：优先原始附件名，没有就用实际落盘名兜底。 */
    private static String shownName(DownloadResult result) {
        if (result.fileName() != null && !result.fileName().isBlank()) {
            return result.fileName();
        }
        return result.relativePath() == null ? "附件（无文件名）" : leafName(result.relativePath());
    }

    /** 取相对路径的文件名部分（SavedFile 用正斜杠拼相对路径，兼容历史带目录的记录）。 */
    private static String leafName(String relativePath) {
        int slash = relativePath.lastIndexOf('/');
        return slash < 0 ? relativePath : relativePath.substring(slash + 1);
    }

    private static String describe(RuntimeException e) {
        return e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage();
    }

    private static final class Counters {
        int current;
        int total;
        int ok;
        int fail;
        int skip;

        GrabCounters snapshot() {
            return new GrabCounters(current, total, ok, fail, skip);
        }
    }

    /** 测试或不需要回调时用。 */
    private enum NoopListener implements GrabListener {
        INSTANCE;

        @Override
        public void onStage(GrabState stage) {
        }

        @Override
        public void onProgress(GrabCounters counters) {
        }

        @Override
        public void onLog(String level, String text) {
        }
    }
}
