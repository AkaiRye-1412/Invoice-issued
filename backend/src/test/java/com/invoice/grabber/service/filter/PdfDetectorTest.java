package com.invoice.grabber.service.filter;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

class PdfDetectorTest {

    @Test
    @DisplayName("扩展名命中即算，忽略大小写与首尾空格")
    void byExtension() {
        assertTrue(PdfDetector.isPdf("invoice.pdf", null));
        assertTrue(PdfDetector.isPdf("INVOICE.PDF", "application/octet-stream"));
        assertTrue(PdfDetector.isPdf("  发票.pdf  ", null));
    }

    @Test
    @DisplayName("扩展名不是 pdf 时不因中间含 .pdf 而误判")
    void trickyNames() {
        assertFalse(PdfDetector.isPdf("invoice.pdf.exe", "application/octet-stream"));
        assertFalse(PdfDetector.isPdf("pdf-invoice.docx", "application/vnd.openxmlformats-officedocument.wordprocessingml.document"));
    }

    @Test
    @DisplayName("无文件名时回落 MIME（QQ 常见 octet-stream 之外的情况）")
    void byMime() {
        assertTrue(PdfDetector.isPdf(null, "application/pdf"));
        assertTrue(PdfDetector.isPdf(null, "APPLICATION/PDF"));
        assertTrue(PdfDetector.isPdf(null, "application/pdf; name=invoice.pdf"));
        assertTrue(PdfDetector.isPdf("", "application/pdf"));
    }

    @Test
    @DisplayName("名不副实时 MIME 兜底也算（宁可多下一次，不漏发票）")
    void nameAndMimeConflict() {
        assertTrue(PdfDetector.isPdf("scan.jpg", "application/pdf"));
        assertTrue(PdfDetector.isPdf("invoice.pdf", "image/jpeg"), "扩展名优先，仍算 PDF");
    }

    @Test
    @DisplayName("两者都不像 PDF 时不算")
    void notPdf() {
        assertFalse(PdfDetector.isPdf("pics.zip", "application/zip"));
        assertFalse(PdfDetector.isPdf(null, null));
        assertFalse(PdfDetector.isPdf("", ""));
    }
}
