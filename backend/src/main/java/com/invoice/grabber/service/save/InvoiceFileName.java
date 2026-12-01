package com.invoice.grabber.service.save;

import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;

import com.invoice.grabber.service.parse.InvoiceInfo;

/**
 * 落盘命名规则。
 *
 * <ul>
 *   <li><b>新抓取模式（2026-12-01 用户确认，当前使用）</b>：按 PDF 内容识别的
 *       {@code 类别-金额-接收日期.pdf}，如 {@code 油票-415.00-2026-10-22.pdf}；
 *       识别不全时兜底为 {@code 未分类-<原附件名>-<日期>.pdf}。见 {@link #ofInvoice}。</li>
 *   <li><b>旧规则（保留兼容）</b>：主题命中关键词时 {@code 关键词-接收日期.pdf}，
 *       未命中沿用原始附件名。见 {@link #of}。</li>
 * </ul>
 *
 * <p>日期取邮件 {@code INTERNALDATE}，按系统时区格式化为 {@code yyyy-M-d}（月日不补零）。
 * 本类只产出「想要的落盘名」这一个字符串，不碰磁盘；重名加序号、非法字符清洗、
 * 不覆盖仍在 {@link FileSaver} / {@link FileNameSanitizer} 里，职责不重复。
 */
public final class InvoiceFileName {

    private static final DateTimeFormatter DATE = DateTimeFormatter.ofPattern("yyyy-M-d");

    private InvoiceFileName() {
    }

    /**
     * @param nameKeyword  主题命中的关键词（配置原样），{@code null}/空白表示未命中
     * @param receivedAt   邮件到达时间毫秒（INTERNALDATE）
     * @param originalName 原始附件名，未命中时沿用
     * @return 期望的落盘文件名；再交给 {@link FileNameSanitizer} 清洗
     */
    public static String of(String nameKeyword, long receivedAt, String originalName) {
        if (nameKeyword == null || nameKeyword.isBlank()) {
            return originalName;
        }
        String date = dateOf(receivedAt);
        return nameKeyword.trim() + "-" + date + ".pdf";
    }

    /**
     * 新抓取模式（2026-12-01 用户确认）：按 PDF 内容识别的「类别-金额-邮件日期」命名。
     *
     * <ul>
     *   <li>类别与金额都识别成功：{@code 油票-415.00-2026-10-22.pdf}；</li>
     *   <li>识别不全（{@link InvoiceInfo#canNameByContent()} 为 false）：
     *       兜底为 {@code 未分类-<原附件名>-<日期>.pdf}，保证文件仍落盘、用户能人工改名。</li>
     * </ul>
     *
     * @param info         解析结果（必定是含目标抬头、应当落盘的）
     * @param receivedAt   邮件到达时间毫秒（INTERNALDATE）
     * @param originalName 原始附件名，兜底命名时用
     */
    public static String ofInvoice(InvoiceInfo info, long receivedAt, String originalName) {
        String date = dateOf(receivedAt);
        if (info.canNameByContent()) {
            return info.category().trim() + "-" + info.amount().trim() + "-" + date + ".pdf";
        }
        String fallback = (originalName == null || originalName.isBlank())
                ? "未知"
                : originalName;
        return "未分类-" + fallback + "-" + date + ".pdf";
    }

    private static String dateOf(long receivedAt) {
        return LocalDate.ofInstant(Instant.ofEpochMilli(receivedAt), ZoneId.systemDefault())
                .format(DATE);
    }
}
