package com.invoice.grabber.service.download;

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
import com.invoice.grabber.service.filter.PendingAttachment;
import com.invoice.grabber.service.save.FileSaver;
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

    public AttachmentDownloader(AttachmentFetcher fetcher, FileSaver saver) {
        this.fetcher = fetcher;
        this.saver = saver;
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
        saver.beginRun();
        int ok = 0;
        int duplicate = 0;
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
            if (!result.success()) {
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
            log.info("[下载完成] 成功 {}，内容重复 {}，失败 {}", ok, duplicate, failed);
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
        try (InputStream in = fetcher.open(item.mailUid(), item.index())) {
            SaveOutcome saved = saver.saveOrReuse(root, item.receivedAt(), item.fileName(), item.index(), in);
            if (saved.duplicate()) {
                // 同一份发票被重复投递：内容已在盘上，不写新文件，但记录照写（避免下轮又下一遍）
                log.info("[跳过] {} → 本地已有同名同大小文件 {}", display, saved.file().relativePath());
                return DownloadResult.duplicate(item.mailUid(), item.attachmentId(), item.fileName(),
                        saved.file().relativePath(), saved.file().size());
            }
            log.info("[成功] {} → 已保存 {}", display, saved.file().relativePath());
            return DownloadResult.ok(item.mailUid(), item.attachmentId(), item.fileName(),
                    saved.file().relativePath(), saved.file().size());
        } catch (AttachmentFetchException e) {
            if (e.kind() == AttachmentFetchException.Kind.CONNECTION_LOST) {
                // 连接死了：继续下一个只会逐个超时，交给编排层中止本轮
                throw MailErrors.unreachable(e);
            }
            log.warn("[失败] {} → {}，下轮自动重试", display, e.getMessage());
            return DownloadResult.failed(item.mailUid(), item.attachmentId(), item.fileName(), e.getMessage());
        } catch (IOException e) {
            if (JakartaAttachmentFetcher.isConnectionLost(e)) {
                throw MailErrors.unreachable(e);
            }
            // 磁盘满、目录被拔走、权限变化等：只影响这一个文件
            String reason = e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage();
            log.warn("[失败] {} → 写入失败：{}，下轮自动重试", display, reason);
            return DownloadResult.failed(item.mailUid(), item.attachmentId(), item.fileName(),
                    "写入文件失败：" + reason);
        }
    }

    private static String displayName(PendingAttachment item) {
        return item.fileName() == null || item.fileName().isBlank()
                ? "附件" + item.index() + "（无文件名）"
                : item.fileName();
    }
}
