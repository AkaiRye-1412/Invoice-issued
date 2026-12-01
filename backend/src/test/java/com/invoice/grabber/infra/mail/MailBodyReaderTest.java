package com.invoice.grabber.infra.mail;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/** 正文去标签：锚点的按钮文字必须留在 URL 前面，否则分不清哪个链接是发票 PDF。 */
class MailBodyReaderTest {

    @Test
    @DisplayName("锚点输出「按钮文字 URL」，顺序不能反(dev-806)")
    void keepsAnchorLabelBeforeUrl() {
        String html = "<div>页头 <a href=\"https://www.17dz.com/official\">亿企发票</a></div>"
                + "<a href=\"https://t.17win.com/KdFQiyd\">PDF发票下载</a>"
                + "<a href=\"https://t.17win.com/0hw5wMc\">OFD发票下载</a>";
        String text = MailBodyReader.stripHtml(html, true);

        int pdfLabel = text.indexOf("PDF发票下载");
        int pdfUrl = text.indexOf("https://t.17win.com/KdFQiyd");
        assertTrue(pdfLabel >= 0 && pdfUrl > pdfLabel, "按钮文字要在 URL 之前：" + text);
        assertTrue(text.contains("亿企发票 https://www.17dz.com/official"), "其它锚点同样保留：" + text);
        assertFalse(text.contains("<a"), "标签要清干净：" + text);
    }

    @Test
    @DisplayName("实体还原：&amp; 还原成 &，否则查询参数会拼错")
    void unescapesEntities() {
        String html = "<p>发票号码：123</p><p><a href=\"https://x.test/a?b=1&amp;c=2\">下载</a></p>";
        String text = MailBodyReader.stripHtml(html, true);
        assertTrue(text.contains("https://x.test/a?b=1&c=2"), text);
        assertTrue(text.contains("发票号码：123"), text);
    }

    @Test
    @DisplayName("纯文本正文原样返回，不做标签清理")
    void plainTextUntouched() {
        String plain = "发票号码：123\n金额：10.00";
        assertTrue(MailBodyReader.stripHtml(plain, false).equals(plain));
    }
}
