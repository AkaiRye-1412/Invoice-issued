package com.invoice.grabber.service.parse;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.List;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import com.sun.net.httpserver.HttpServer;

/**
 * 正文发票取件：只认真实 PDF 链接（2026-12-01 二轮规则）。
 *
 * <p>早先版本在没有直链时会把正文文字渲染成自制 PDF，用户目录里因此出现一堆
 * "电子发票信息（由邮件正文提取）"的文件——那不是发票。现在这类邮件必须跳过，
 * 这条约束由 {@code resolve} 抛异常 + 下载层记"跳过"来保证。
 */
class InvoiceBodyResolverTest {

    private final InvoiceBodyResolver resolver = new InvoiceBodyResolver();

    private HttpServer server;
    private String baseUrl;

    /** 本地 HTTP 桩：/real 返回 %PDF 字节，/html 返回网页，/ofd 返回 OFD 压缩包字节。 */
    @BeforeEach
    void startServer() throws IOException {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/real", exchange -> respond(exchange, "%PDF-1.7\n% 真发票\n".getBytes(StandardCharsets.US_ASCII)));
        server.createContext("/html", exchange -> respond(exchange,
                "<!DOCTYPE html><html>扫码领票</html>".getBytes(StandardCharsets.UTF_8)));
        server.createContext("/ofd", exchange -> respond(exchange, "PK\u0003\u0004OFD".getBytes(StandardCharsets.ISO_8859_1)));
        server.start();
        baseUrl = "http://127.0.0.1:" + server.getAddress().getPort();
    }

    @AfterEach
    void stopServer() {
        server.stop(0);
    }

    private static void respond(com.sun.net.httpserver.HttpExchange exchange, byte[] body) throws IOException {
        exchange.sendResponseHeaders(200, body.length);
        try (OutputStream out = exchange.getResponseBody()) {
            out.write(body);
        }
    }

    @Test
    @DisplayName("锚点写「PDF发票下载」的链接优先于正文前面的官网链接(dev-806)")
    void prefersAnchorLabelledPdf() {
        // 真实形态：页头先出现官网链接，下载按钮在后面
        String body = "亿企发票，领先的多场景发票服务平台 https://www.17dz.com/official "
                + "PDF发票下载 https://t.17win.com/KdFQiyd "
                + "OFD发票下载 https://t.17win.com/0hw5wMc";
        assertEquals("https://t.17win.com/KdFQiyd", resolver.findPdfLink(body));
    }

    @Test
    @DisplayName("按钮只写「下载发票」也认(dev-诺诺)：排在 PDF 线索之后、官网链接之前")
    void acceptsPlainDownloadLabel() {
        String body = "了解诺诺 https://www.nuonuo.com/nuonuo/web/aboutone/index/index.html "
                + "下载发票 https://nnfp.jss.com.cn/8tq8z=OLGG-JD=R";
        assertEquals("https://nnfp.jss.com.cn/8tq8z=OLGG-JD=R", resolver.findPdfLink(body));
    }

    @Test
    @DisplayName("税务局版式文件接口：OFD 链接自动换成 Wjgs=PDF 作为候选(dev-山西280)")
    void derivesPdfVariantFromOfdLink() {
        String body = "点击下载OFD文件 https://dppt.shanxi.chinatax.gov.cn:8443/kpfw/fpjfzz/v1/exportDzfpwjEwm"
                + "?Wjgs=OFD&Jym=806A&Fphm=26142000000056271706";
        List<InvoiceBodyResolver.Candidate> candidates = resolver.candidates(body);
        assertTrue(candidates.stream().anyMatch(c -> c.url().contains("Wjgs=PDF")),
                "应有 Wjgs=PDF 候选：" + candidates);
        assertEquals(2, candidates.stream().filter(c -> c.url().contains("Wjgs=PDF"))
                .findFirst().orElseThrow().rank(), "OFD 改造出来的候选优先级靠后");
    }

    @Test
    @DisplayName("税务局 PDF 直链：&amp; 还原成 &")
    void picksTaxPdfLink() {
        String body = "下载PDF https://dppt.henan.chinatax.gov.cn:8443/kpfw/fpjfzz/v1/exportDzfpwjEwm"
                + "?Wjgs=PDF&amp;Fphm=2641";
        String link = resolver.findPdfLink(body);
        assertNotNull(link);
        assertTrue(link.contains("Wjgs=PDF&Fphm"), "&amp; 要还原成 &：" + link);
    }

    @Test
    @DisplayName("阿里发票：跳过旺旺客服链接，选中淘宝发票下载接口(dev-阿里20.65)")
    void skipsWangwangLink() {
        String body = "已开票 联系商家 http://amos.alicdn.com/msg.aw?v=2&uid=xxx "
                + "点击下载电子发票 https://einvoice.taobao.com//api/invoice/downloadMailInvoice?token=abc123&from=mail";
        String link = resolver.findPdfLink(body);
        assertNotNull(link);
        assertTrue(link.contains("downloadMailInvoice"), "应选中发票下载接口：" + link);
    }

    @Test
    @DisplayName("正文没有任何链接：抛异常，由下载层跳过（不再渲染假 PDF）")
    void noLinkThrows() {
        IOException e = org.junit.jupiter.api.Assertions.assertThrows(IOException.class,
                () -> resolver.resolve("尊敬的友商，您好！您的购货发票已添加至附件，请下载查收！"));
        assertTrue(e.getMessage().contains("没有发票 PDF 下载链接"), e.getMessage());
        assertNull(resolver.findPdfLink("尊敬的友商，您好！"));
    }

    @Test
    @DisplayName("链接全是网页/短链：全部试完抛异常，不落盘")
    void noPdfAmongLinksThrows() {
        String body = "扫码领票 " + baseUrl + "/html 另一个页面 " + baseUrl + "/ofd";
        IOException e = org.junit.jupiter.api.Assertions.assertThrows(IOException.class,
                () -> resolver.resolve(body));
        assertTrue(e.getMessage().contains("没拿到 PDF"), e.getMessage());
    }

    @Test
    @DisplayName("第一个候选是网页、第二个是真 PDF：自动试下一个")
    void fallsThroughToRealPdf() throws Exception {
        String body = "PDF发票下载 " + baseUrl + "/html 下载发票 " + baseUrl + "/real";
        byte[] pdf = resolver.resolve(body);
        assertTrue(InvoiceBodyResolver.looksLikePdf(pdf), "应拿到第二个链接的 PDF");
    }

    @Test
    @DisplayName("PDF 字节判定：认 %PDF- 头，拒绝 HTML 与 OFD 压缩包")
    void pdfSignature() {
        assertTrue(InvoiceBodyResolver.looksLikePdf("%PDF-1.7\n%....".getBytes(StandardCharsets.US_ASCII)));
        assertFalse(InvoiceBodyResolver.looksLikePdf("<!DOCTYPE html>".getBytes(StandardCharsets.UTF_8)));
        assertFalse(InvoiceBodyResolver.looksLikePdf("PK\u0003\u0004".getBytes(StandardCharsets.ISO_8859_1)));
    }

    @Test
    @DisplayName("正文为空：抛异常并说明原因")
    void emptyBodyThrows() {
        IOException e = org.junit.jupiter.api.Assertions.assertThrows(IOException.class,
                () -> resolver.resolve("  "));
        assertTrue(e.getMessage().contains("正文为空"), e.getMessage());
    }
}
