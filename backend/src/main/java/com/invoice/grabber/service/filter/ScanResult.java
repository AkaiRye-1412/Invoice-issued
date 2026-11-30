package com.invoice.grabber.service.filter;

import java.util.List;

/**
 * 一次扫描的汇总。
 *
 * @param scanned     实际扫描封数（中止时为已扫部分）
 * @param matched     命中筛选条件的邮件封数（可能为 0 封，甚至命中邮件里没有 PDF）
 * @param attachments 待下载的 PDF 附件清单，M6 的 {@code total} 即它的 size
 * @param cancelled   是否被中止；{@code true} 时前三项都只是部分结果
 */
public record ScanResult(int scanned, int matched, List<PendingAttachment> attachments, boolean cancelled) {

    public ScanResult {
        attachments = attachments == null ? List.of() : List.copyOf(attachments);
    }

    public static ScanResult empty() {
        return new ScanResult(0, 0, List.of(), false);
    }

    /** 没有任何待下载附件（此时按 R13 汇总为 0/0/0，不报错）。 */
    public boolean nothingToDownload() {
        return attachments.isEmpty();
    }
}
