package com.invoice.grabber.service.parse;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/** 压缩包附件取 PDF：票根 ETC 那种「XML + PDF + OFD」的包只认 PDF。 */
class ZipInvoiceExtractorTest {

    private final ZipInvoiceExtractor extractor = new ZipInvoiceExtractor();

    private static byte[] zip(Map<String, byte[]> entries) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        try (ZipOutputStream zos = new ZipOutputStream(out)) {
            for (Map.Entry<String, byte[]> e : entries.entrySet()) {
                zos.putNextEntry(new ZipEntry(e.getKey()));
                zos.write(e.getValue());
                zos.closeEntry();
            }
        }
        return out.toByteArray();
    }

    private static byte[] fakePdf(String body) {
        return ("%PDF-1.4\n" + body + "\n%%EOF\n").getBytes(StandardCharsets.UTF_8);
    }

    @Test
    @DisplayName("ECT 发票压缩包(dev-苏E26L2A)：包内 XML+PDF+OFD，只取 PDF")
    void picksPdfFromRealWorldZip() throws Exception {
        Map<String, byte[]> entries = new LinkedHashMap<>();
        entries.put("G1511370040_xml_b6e1cab0.xml", "<xml/>".getBytes(StandardCharsets.UTF_8));
        entries.put("G1511370040_b6e1cab0.pdf", fakePdf("发票本体"));
        entries.put("G1511370040_ofd_b6e1cab0.ofd", "PK\u0003\u0004ofd".getBytes(StandardCharsets.ISO_8859_1));
        byte[] archive = zip(entries);

        assertTrue(ZipInvoiceExtractor.looksLikeZip(archive));
        ZipInvoiceExtractor.Extracted result = extractor.extract(archive);

        assertEquals("G1511370040_b6e1cab0.pdf", result.entryName(), "要用包内文件名兜底命名");
        assertTrue(InvoiceBodyResolver.looksLikePdf(result.pdf()));
        assertTrue(new String(result.pdf(), StandardCharsets.UTF_8).contains("发票本体"), "取到的应是那张 PDF");
    }

    @Test
    @DisplayName("包里只有 OFD/XML：报错，由下载层按跳过处理")
    void zipWithoutPdfFails() throws Exception {
        byte[] archive = zip(Map.of(
                "a.xml", "<xml/>".getBytes(StandardCharsets.UTF_8),
                "a.ofd", "PK\u0003\u0004ofd".getBytes(StandardCharsets.ISO_8859_1)));

        IOException e = assertThrows(IOException.class, () -> extractor.extract(archive));
        assertTrue(e.getMessage().contains("没有 PDF"), e.getMessage());
    }

    @Test
    @DisplayName("扩展名是 .pdf 但内容不是：忽略，别把坏文件当发票存下")
    void skipsFakePdfEntry() throws Exception {
        byte[] archive = zip(Map.of("broken.pdf", "<html>不是发票</html>".getBytes(StandardCharsets.UTF_8)));
        IOException e = assertThrows(IOException.class, () -> extractor.extract(archive));
        assertTrue(e.getMessage().contains("没有 PDF"), e.getMessage());
    }

    @Test
    @DisplayName("包内多张 PDF：取最大的那张")
    void picksLargestPdf() throws Exception {
        byte[] archive = zip(new LinkedHashMap<>(Map.of(
                "small.pdf", fakePdf("小"),
                "big.pdf", fakePdf("大".repeat(500)))));
        ZipInvoiceExtractor.Extracted result = extractor.extract(archive);
        assertEquals("big.pdf", result.entryName());
    }

    @Test
    @DisplayName("忽略 __MACOSX 与隐藏文件；子目录只取文件名")
    void ignoresNoiseAndStripsPath() throws Exception {
        Map<String, byte[]> entries = new LinkedHashMap<>();
        entries.put("__MACOSX/._a.pdf", fakePdf("mac资源分支"));
        entries.put("invoices/2026/ticket.pdf", fakePdf("真票"));
        ZipInvoiceExtractor.Extracted result = extractor.extract(zip(entries));
        assertEquals("ticket.pdf", result.entryName());
    }

    @Test
    @DisplayName("不是 zip：报错")
    void notZip() {
        assertFalse(ZipInvoiceExtractor.looksLikeZip("%PDF-1.4".getBytes(StandardCharsets.US_ASCII)));
        IOException e = assertThrows(IOException.class,
                () -> extractor.extract("hello".getBytes(StandardCharsets.UTF_8)));
        assertTrue(e.getMessage().contains("不是有效的压缩包"), e.getMessage());
    }
}
