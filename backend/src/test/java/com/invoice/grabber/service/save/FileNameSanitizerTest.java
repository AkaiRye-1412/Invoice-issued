package com.invoice.grabber.service.save;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * 落盘文件名清洗规则（03 §3.2 第 7 点）的逐条验证。
 *
 * <p>这些规则看起来琐碎，但每一条都对应一次真实的落盘失败：带冒号的名字、
 * 以点结尾的名字、{@code CON.pdf} 这种保留名，在 Windows 上都写不进去。
 */
class FileNameSanitizerTest {

    @Test
    @DisplayName("正常名字原样保留")
    void keepsNormalName() {
        assertEquals("发票.pdf", FileNameSanitizer.sanitize("发票.pdf", 1));
        assertEquals("Invoice-2026_11.PDF", FileNameSanitizer.sanitize("Invoice-2026_11.PDF", 1));
    }

    @Test
    @DisplayName("非法字符与控制字符替换为下划线")
    void replacesIllegalCharacters() {
        assertEquals("a_b_c__d_e_f_g_h_i.pdf",
                FileNameSanitizer.sanitize("a:b*c?\"d<e>f|g\\h/i.pdf", 1));
        assertEquals("a_b.pdf", FileNameSanitizer.sanitize("a\u0001b.pdf", 1));
    }

    @Test
    @DisplayName("去掉结尾的点与空格（Windows 不允许以此结尾）")
    void stripsTrailingDotsAndSpaces() {
        assertEquals("发票.pdf", FileNameSanitizer.sanitize("发票.pdf. ", 1));
        assertEquals("发票.pdf", FileNameSanitizer.sanitize("发票.pdf...", 1));
    }

    @Test
    @DisplayName("没有扩展名时补 .pdf（靠 MIME 判成 PDF 的情况）")
    void appendsPdfExtension() {
        assertEquals("invoice.pdf", FileNameSanitizer.sanitize("invoice", 1));
        assertEquals("发票 2026.pdf", FileNameSanitizer.sanitize("发票 2026", 1));
    }

    @Test
    @DisplayName("Windows 保留名加前缀（含带扩展名形式）")
    void escapesReservedNames() {
        assertEquals("_CON.pdf", FileNameSanitizer.sanitize("CON.pdf", 1));
        assertEquals("_con.pdf", FileNameSanitizer.sanitize("con", 1));
        assertEquals("_COM1.x.pdf", FileNameSanitizer.sanitize("COM1.x", 1));
        // 只是以保留名开头、并非保留名，不该加前缀
        assertEquals("CONTRACT.pdf", FileNameSanitizer.sanitize("CONTRACT.pdf", 1));
    }

    @Test
    @DisplayName("空名字用 附件<序号>.pdf 兜底")
    void fallsBackWhenNameMissing() {
        assertEquals("附件3.pdf", FileNameSanitizer.sanitize(null, 3));
        assertEquals("附件2.pdf", FileNameSanitizer.sanitize("   ", 2));
        assertEquals("附件1.pdf", FileNameSanitizer.sanitize("...", 1));
    }

    @Test
    @DisplayName("超长名字截断主名、保留扩展名，总长不超过 120")
    void truncatesLongName() {
        String longName = "发".repeat(300) + ".pdf";
        String sanitized = FileNameSanitizer.sanitize(longName, 1);

        assertEquals(FileNameSanitizer.MAX_LENGTH, sanitized.length());
        assertTrue(sanitized.endsWith(".pdf"));
    }

    @Test
    @DisplayName("重名序号插在扩展名之前，且不把总长撑爆")
    void sequenceGoesBeforeExtension() {
        assertEquals("发票(1).pdf", FileNameSanitizer.withSequence("发票.pdf", 1));
        assertEquals("发票(12).pdf", FileNameSanitizer.withSequence("发票.pdf", 12));

        String longName = "a".repeat(118) + ".pdf";
        String sequenced = FileNameSanitizer.withSequence(longName, 1);
        assertEquals(FileNameSanitizer.MAX_LENGTH, sequenced.length());
        assertTrue(sequenced.endsWith("(1).pdf"), sequenced);
    }
}
