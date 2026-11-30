package com.invoice.grabber.service.save;

import java.util.Locale;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * 落盘文件名清洗（03 §3.2 第 7 点，评审 D5）。
 *
 * <p>R11 说"沿用附件原名"，但 Windows 上直接沿用会失败：附件名来自发件人，
 * 可能含 {@code : * ? " < > |}、可能是 {@code CON} 这种保留名、可能以点结尾。
 * 所以落盘名 = 原名 → 清洗 → （必要时）加序号，而<b>去重键仍用未清洗原名</b>，
 * 这样清洗规则日后调整不会让历史记录失效。
 *
 * <p>这里只做纯字符串处理，不碰磁盘——重名判定在 {@link FileSaver}。
 */
public final class FileNameSanitizer {

    /** 总长上限（按 UTF-16 计）：为 {@code 保存根目录/年/月/} 与 260 字符路径上限留余量。 */
    static final int MAX_LENGTH = 120;

    /** Windows 非法字符 + 控制字符。 */
    private static final Pattern ILLEGAL = Pattern.compile("[\\\\/:*?\"<>|\\p{Cntrl}]");

    private static final Set<String> RESERVED = Set.of(
            "CON", "PRN", "AUX", "NUL",
            "COM1", "COM2", "COM3", "COM4", "COM5", "COM6", "COM7", "COM8", "COM9",
            "LPT1", "LPT2", "LPT3", "LPT4", "LPT5", "LPT6", "LPT7", "LPT8", "LPT9");

    private FileNameSanitizer() {
    }

    /**
     * 清洗一个附件名。
     *
     * @param originalName    解码后的原始文件名，可为 {@code null}
     * @param attachmentIndex 附件序号，用于无可用名字时的兜底名 {@code 附件<N>.pdf}
     * @return 可直接落盘的文件名（不含目录部分）
     */
    public static String sanitize(String originalName, int attachmentIndex) {
        String fallback = "附件" + Math.max(attachmentIndex, 1) + ".pdf";
        String name = originalName == null ? "" : originalName.trim();
        if (name.isEmpty()) {
            return fallback;
        }

        // 1) 非法字符与控制字符 → "_"（顺带消掉目录穿越的可能性）
        name = ILLEGAL.matcher(name).replaceAll("_");

        // 2) 去掉结尾的点与空格：Windows 不允许文件名以此结尾（"发票.pdf. " → "发票.pdf"）
        name = stripTrailingDots(name);
        if (name.isEmpty()) {
            return fallback;
        }

        // 3) 补 .pdf：附件没有扩展名时（靠 MIME 判成 PDF 的情况）留一个无扩展名文件毫无意义
        if (!name.toLowerCase(Locale.ROOT).endsWith(".pdf")) {
            name = name + ".pdf";
        }

        // 4) 主名做保留名检查：CON → _CON（带扩展名同样处理）
        name = escapeReserved(name);

        // 5) 长度：主名截断、保留扩展名
        name = truncate(name);

        // 6) 兜底：只剩扩展名或全被清掉时给个可读名
        if (isBlankMain(name)) {
            return fallback;
        }
        return name;
    }

    /**
     * 生成重名后的名字：{@code 发票.pdf} → {@code 发票(1).pdf}（评审 D6-①）。
     *
     * <p>序号是给"同一目录里已有同名文件"用的，**不参与去重键**。
     */
    public static String withSequence(String fileName, int sequence) {
        String ext = extension(fileName);
        String main = fileName.substring(0, fileName.length() - ext.length());
        String suffix = "(" + sequence + ")";
        int room = MAX_LENGTH - ext.length() - suffix.length();
        if (main.length() > room) {
            main = main.substring(0, Math.max(room, 1));
        }
        return main + suffix + ext;
    }

    static String extension(String fileName) {
        int dot = fileName.lastIndexOf('.');
        return dot <= 0 ? "" : fileName.substring(dot);
    }

    private static String stripTrailingDots(String name) {
        int end = name.length();
        while (end > 0 && (name.charAt(end - 1) == '.' || name.charAt(end - 1) == ' ')) {
            end--;
        }
        return name.substring(0, end);
    }

    private static String escapeReserved(String name) {
        String ext = extension(name);
        String main = name.substring(0, name.length() - ext.length());
        String upper = main.toUpperCase(Locale.ROOT);
        // "CON" 与 "CON.tar.gz" 都算命中（Windows 只看第一个点前的部分）
        int dot = upper.indexOf('.');
        String stem = dot < 0 ? upper : upper.substring(0, dot);
        if (RESERVED.contains(stem)) {
            return "_" + name;
        }
        return name;
    }

    private static String truncate(String name) {
        if (name.length() <= MAX_LENGTH) {
            return name;
        }
        String ext = extension(name);
        String main = name.substring(0, name.length() - ext.length());
        int room = MAX_LENGTH - ext.length();
        if (room <= 0) {
            // 扩展名本身超长（几乎不可能），整体硬截断
            return name.substring(0, MAX_LENGTH);
        }
        return main.substring(0, room) + ext;
    }

    private static boolean isBlankMain(String name) {
        String ext = extension(name);
        String main = name.substring(0, name.length() - ext.length());
        return main.isEmpty() || main.chars().allMatch(c -> c == '.' || c == ' ');
    }
}
