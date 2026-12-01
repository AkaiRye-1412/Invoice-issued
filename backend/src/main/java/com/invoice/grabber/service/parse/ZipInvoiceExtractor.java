package com.invoice.grabber.service.parse;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.Locale;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * 压缩包附件取件（2026-12-01 用户新增）：发票以 {@code .zip} 形式投递时，把包里的 PDF 取出来。
 *
 * <p>真实形态（票根 ETC 通行费发票，uid=1560）：一个 105KB 的 zip 里同时放
 * {@code xxx.xml}（发票原始数据）、{@code xxx.pdf}（版式文件）、{@code xxx.ofd}。
 * 我们只要 PDF——XML/OFD 是给系统对接用的，不能报销也不能归档。
 *
 * <p>两条纪律：
 * <ol>
 *   <li><b>只解一层</b>。嵌套 zip 不递归，避免恶意构造的压缩炸弹把磁盘塞满；</li>
 *   <li><b>有上限</b>：条目数与单条解压后大小都设了顶，超出即失败，宁可漏一张也不让程序被拖死。</li>
 * </ol>
 *
 * <p>包里有多张票（少见，一趟高速多段开票）时取<b>最大</b>那张：文件最大通常是主票，
 * 且多张时文件名带序号，取哪张都得有人核对，取大的至少信息完整。
 */
public final class ZipInvoiceExtractor {

    private static final Logger log = LoggerFactory.getLogger("app.business");

    /** 单个条目解压后的上限：正常发票 PDF 100~200KB，32MB 足够宽松。 */
    static final long MAX_ENTRY_BYTES = 32L * 1024 * 1024;
    /** 条目数上限：正常 zip 不超过几个文件。 */
    static final int MAX_ENTRIES = 200;

    /** 取出的一张 PDF。 */
    public record Extracted(String entryName, byte[] pdf) {
    }

    /** zip 文件头 {@code PK\u0003\u0004}（空包是 {@code PK\u0005\u0006}）。 */
    public static boolean looksLikeZip(byte[] bytes) {
        if (bytes == null || bytes.length < 4) {
            return false;
        }
        return bytes[0] == 'P' && bytes[1] == 'K'
                && ((bytes[2] == 3 && bytes[3] == 4) || (bytes[2] == 5 && bytes[3] == 6));
    }

    /**
     * 从 zip 字节里取出 PDF。
     *
     * @throws IOException 不是 zip、条目超限，或包里没有 PDF（只有 OFD/XML）
     */
    public Extracted extract(byte[] zipBytes) throws IOException {
        if (!looksLikeZip(zipBytes)) {
            throw new IOException("附件不是有效的压缩包");
        }
        String bestName = null;
        byte[] bestPdf = null;
        long total = 0;
        int count = 0;

        try (ZipInputStream zin = new ZipInputStream(new java.io.ByteArrayInputStream(zipBytes))) {
            ZipEntry entry;
            while ((entry = zin.getNextEntry()) != null) {
                if (++count > MAX_ENTRIES) {
                    throw new IOException("压缩包条目过多（超过 " + MAX_ENTRIES + " 个）");
                }
                if (entry.isDirectory()) {
                    continue;
                }
                String name = entry.getName() == null ? "" : entry.getName();
                if (isNoise(name)) {
                    continue;
                }
                byte[] content = readEntry(zin, name);
                total += content.length;
                if (total > MAX_ENTRY_BYTES * 4) {
                    throw new IOException("压缩包解压后过大");
                }
                if (!name.toLowerCase(Locale.ROOT).endsWith(".pdf")) {
                    continue;
                }
                if (!InvoiceBodyResolver.looksLikePdf(content)) {
                    // 扩展名是 pdf 但内容不是，跳过，别把坏文件当发票存下来
                    log.warn("[解压] {} 内容不是 PDF，忽略", name);
                    continue;
                }
                if (bestPdf == null || content.length > bestPdf.length) {
                    bestPdf = content;
                    bestName = baseName(name);
                }
            }
        }
        if (bestPdf == null) {
            throw new IOException("压缩包里没有 PDF（可能只有 OFD/XML）");
        }
        log.info("[解压] 从压缩包取出 {}（{} 字节）", bestName, bestPdf.length);
        return new Extracted(bestName, bestPdf);
    }

    /** 读取条目内容，超过上限即中断。 */
    private static byte[] readEntry(InputStream in, String name) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] buf = new byte[8192];
        int n;
        while ((n = in.read(buf)) != -1) {
            if (out.size() + n > MAX_ENTRY_BYTES) {
                throw new IOException("压缩包内文件过大：" + name);
            }
            out.write(buf, 0, n);
        }
        return out.toByteArray();
    }

    /** macOS 的 __MACOSX、隐藏文件等噪声条目。 */
    private static boolean isNoise(String name) {
        String lower = name.toLowerCase(Locale.ROOT);
        return lower.startsWith("__macosx/") || lower.contains("/__macosx/")
                || lower.endsWith("/.ds_store") || lower.equals(".ds_store");
    }

    /** 去掉路径只留文件名：包内常有子目录。 */
    private static String baseName(String name) {
        String normalized = name.replace('\\', '/');
        int slash = normalized.lastIndexOf('/');
        return slash >= 0 ? normalized.substring(slash + 1) : normalized;
    }
}
