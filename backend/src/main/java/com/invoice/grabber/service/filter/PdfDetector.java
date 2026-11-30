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
}
