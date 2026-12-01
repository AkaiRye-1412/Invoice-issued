package com.invoice.grabber.service.filter;

import java.util.Locale;

/**
 * 「仅 PDF」（R8）的判定口径 —— IC2：**扩展名优先 + MIME 兜底**。
 *
 * <p>为什么不能只认 MIME：QQ 邮箱里大量附件的 Content-Type 是
 * {@code application/octet-stream}，只看 MIME 会漏抓本该抓的发票。
 * 为什么不能只认扩展名：附件可能没有 filename 参数，此时只能看 MIME。
 *
 * <p>两边任一命中即算 PDF——两者矛盾时（`.pdf` 但 MIME 是图片，或反之）宁可多下一次，
 * 也不漏发票；判定结果**不参与去重键**（03 §3.2），口径以后调整不影响历史记录。
 */
public final class PdfDetector {

    private PdfDetector() {
    }

    public static boolean isPdf(String fileName, String contentType) {
        if (fileName != null) {
            String name = fileName.trim().toLowerCase(Locale.ROOT);
            if (name.endsWith(".pdf")) {
                return true;
            }
        }
        if (contentType != null) {
            String type = contentType.toLowerCase(Locale.ROOT);
            // 去掉 "; name=..." 之类的参数后比较
            int semicolon = type.indexOf(';');
            if (semicolon >= 0) {
                type = type.substring(0, semicolon);
            }
            return type.trim().equals("application/pdf");
        }
        return false;
    }

    /**
     * 是否压缩包附件（2026-12-01 用户新增：票根 ETC 发票以 zip 投递，包内有 PDF）。
     *
     * <p>同样「扩展名优先 + MIME 兜底」：QQ 邮箱常把 zip 标成 {@code application/octet-stream}，
     * 只认 MIME 会漏；而 {@code octet-stream} 又太宽，不能反过来当成 zip 的依据。
     * 真正的兜底是下载后看文件头（{@code PK\u0003\u0004}），见 {@code ZipInvoiceExtractor}。
     */
    public static boolean isZip(String fileName, String contentType) {
        if (fileName != null) {
            String name = fileName.trim().toLowerCase(Locale.ROOT);
            if (name.endsWith(".zip")) {
                return true;
            }
        }
        if (contentType != null) {
            String type = contentType.toLowerCase(Locale.ROOT);
            int semicolon = type.indexOf(';');
            if (semicolon >= 0) {
                type = type.substring(0, semicolon);
            }
            type = type.trim();
            return type.equals("application/zip") || type.equals("application/x-zip-compressed")
                    || type.equals("multipart/x-zip");
        }
        return false;
    }
}
