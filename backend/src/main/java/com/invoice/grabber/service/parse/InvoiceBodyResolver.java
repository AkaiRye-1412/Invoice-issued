package com.invoice.grabber.service.parse;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.URL;
import java.net.URLConnection;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * "正文发票"解析器：邮件没有 PDF 附件、发票信息靠正文里的下载链接给出时的取件渠道。
 *
 * <p><b>只认真实 PDF</b>（2026-12-01 二轮确认）：早先版本在没有直链时会把正文文字渲染成一张
 * 自制 PDF 顶上，结果用户目录里出现一堆"电子发票信息（由邮件正文提取）"的文件——那不是发票，
 * 只有信息摘要，不能报销也不能归档。现在取消这条路径：<b>拿不到真正的发票 PDF 就不落盘</b>，
 * 留给下载层按"跳过"处理。
 *
 * <p>取件优先级（越靠前越可信）：
 * <ol>
 *   <li>锚点文字里带 <b>PDF</b> 的链接（如「PDF发票下载」「点击下载PDF文件」）——
 *       各发票平台的下载按钮几乎都是这种写法；</li>
 *   <li>锚点文字里带 <b>下载</b> 的链接（如「下载发票」「点此下载」）；</li>
 *   <li>URL 本身带 PDF 特征（{@code .pdf}、{@code Wjgs=PDF}、淘宝/京东发票下载接口）；</li>
 *   <li>税务局版式文件接口的 <b>OFD/XML</b> 链接——把 {@code Wjgs=OFD} 换成 {@code Wjgs=PDF}
 *       通常就能拿到同一张票的 PDF（山西、河南等电子税务局都是这个接口）。</li>
 * </ol>
 *
 * <p>候选按上述顺序逐个尝试，用 {@code %PDF-} 魔数验证，第一个真的是 PDF 的就用。
 * 全部失败则抛 {@link IOException}，由下载层记为"跳过"，下轮再判。
 */
public class InvoiceBodyResolver {

    private static final Logger log = LoggerFactory.getLogger("app.business");

    /** 匹配正文里的 http(s) 链接（HTML 属性或纯文本），截至引号/空白/</>。 */
    private static final Pattern URL_PATTERN = Pattern.compile(
            "https?://[^\\s\"'<>（）]+", Pattern.CASE_INSENSITIVE);
    /** 明确指向 PDF 的线索：.pdf 结尾、导出 PDF 的查询参数、电商发票下载接口。 */
    private static final Pattern PDF_LINK_HINT = Pattern.compile(
            "(?:\\.pdf(?:\\?|$)|[?&](?:Wjgs|wjgs|type|format)=pdf"
                    + "|downloadMailInvoice|downloadInvoice|einvoice\\.taobao|/api/invoice/)",
            Pattern.CASE_INSENSITIVE);
    /** 明显的非 PDF 线索（扫码领票页面、css、图片、旺旺客服链接等），命中则跳过。 */
    private static final Pattern NON_PDF_HINT = Pattern.compile(
            "(?:(?:^|\\.)amos\\.alicdn|msg\\.aw|\\.(?:css|js|png|jpg|jpeg|gif|zip|ofd|xml)(?:\\?|$)"
                    + "|insite|clue-form|invite)",
            Pattern.CASE_INSENSITIVE);
    /** 税务局版式文件接口的 OFD/XML 链接：把格式参数换成 PDF 可复用同一接口。 */
    private static final Pattern OFD_XML_LINK = Pattern.compile(
            "[?&](?:Wjgs|wjgs)=(?:ofd|xml)(?:&|$)", Pattern.CASE_INSENSITIVE);

    /** 锚点文字回看的字符数：`<a>PDF发票下载</a>` 在正文里表现为"PDF发票下载 URL"，文字在 URL 前面。 */
    private static final int LABEL_WINDOW = 40;
    /** 最多试几个候选：够覆盖"PDF按钮失败 → OFD 变体"的常见组合，又不至于把一封邮件拖很久。 */
    private static final int MAX_ATTEMPTS = 4;

    private static final int CONNECT_TIMEOUT_MS = 15_000;
    private static final int READ_TIMEOUT_MS = 30_000;
    private static final long MAX_DOWNLOAD_BYTES = 20L * 1024 * 1024;

    /** 一个候选链接及其可信度（数字越小越先试）。 */
    record Candidate(String url, int rank) {
    }

    /**
     * 从正文取出发票 PDF 字节。
     *
     * @return 下载到的真实 PDF 字节
     * @throws IOException 正文里没有可用链接，或所有候选都拿不到 PDF
     */
    public byte[] resolve(String bodyText) throws IOException {
        if (bodyText == null || bodyText.isBlank()) {
            throw new IOException("正文为空，无法提取发票");
        }
        List<Candidate> candidates = candidates(bodyText);
        if (candidates.isEmpty()) {
            throw new IOException("正文里没有发票 PDF 下载链接");
        }
        StringBuilder tried = new StringBuilder();
        int attempts = 0;
        for (Candidate candidate : candidates) {
            if (attempts++ >= MAX_ATTEMPTS) {
                break;
            }
            try {
                byte[] pdf = download(candidate.url());
                log.info("[正文发票] 从链接下载 PDF：{}（{} 字节）", candidate.url(), pdf.length);
                return pdf;
            } catch (IOException e) {
                if (tried.length() > 0) {
                    tried.append("；");
                }
                tried.append(candidate.url()).append(" → ").append(e.getMessage());
                log.info("[正文发票] 该链接不是 PDF，试下一个：{} → {}", candidate.url(), e.getMessage());
            }
        }
        throw new IOException("正文链接里没拿到 PDF（" + tried + "）");
    }

    /** 按可信度排序去重后的候选链接；没有候选返回空表。 */
    List<Candidate> candidates(String bodyText) {
        List<Candidate> raw = new ArrayList<>();
        Set<String> seen = new LinkedHashSet<>();
        Matcher m = URL_PATTERN.matcher(bodyText);
        while (m.find()) {
            String url = decodeAmp(trimTrailingPunct(m.group()));
            if (NON_PDF_HINT.matcher(url).find()) {
                continue;
            }
            String label = labelBefore(bodyText, m.start());
            String effective = url;
            int rank = rankOf(url, label);
            // 税务局版式文件接口：OFD/XML 链接本身肯定不是 PDF，直接把 Wjgs 换成 PDF 再试
            if (OFD_XML_LINK.matcher(url).find()) {
                effective = url.replaceAll("(?i)([?&](?:Wjgs|wjgs))=(?:ofd|xml)", "$1=PDF");
                rank = Math.max(rank, 2);
            }
            if (seen.add(effective)) {
                raw.add(new Candidate(effective, rank));
            }
        }
        // 稳定排序：同分数的保持正文出现顺序
        List<Candidate> sorted = new ArrayList<>(raw);
        sorted.sort((a, b) -> Integer.compare(a.rank(), b.rank()));
        return sorted;
    }

    /** 最可信的候选 URL；没有返回 {@code null}。 */
    String findPdfLink(String bodyText) {
        List<Candidate> list = candidates(bodyText);
        return list.isEmpty() ? null : list.get(0).url();
    }

    /** 可信度打分：0=锚点写 PDF，1=锚点写下载或 URL 带 PDF 特征，2=OFD/XML 变体，3=其他。 */
    private static int rankOf(String url, String label) {
        String upperLabel = label.toUpperCase(Locale.ROOT);
        if (upperLabel.contains("PDF")) {
            return 0;
        }
        if (label.contains("下载")) {
            return 1;
        }
        if (PDF_LINK_HINT.matcher(url).find()) {
            return 1;
        }
        if (OFD_XML_LINK.matcher(url).find()) {
            return 2;
        }
        return 3;
    }

    /** 取 URL 前面的一小段文字，用来判断"这个链接的按钮写的是什么"。 */
    private static String labelBefore(String bodyText, int urlStart) {
        int from = Math.max(0, urlStart - LABEL_WINDOW);
        return bodyText.substring(from, urlStart).replaceAll("\\s+", " ").trim();
    }

    private static String trimTrailingPunct(String url) {
        String s = url;
        while (!s.isEmpty() && ".,;)】，。；".indexOf(s.charAt(s.length() - 1)) >= 0) {
            s = s.substring(0, s.length() - 1);
        }
        return s;
    }

    /** HTML 正文里的 &amp; 还原成 &，否则查询参数会拼错。 */
    private static String decodeAmp(String url) {
        return url.replace("&amp;", "&");
    }

    /** 下载链接字节，限制大小与超时；非 PDF 内容按失败处理（交给调用方试下一个候选）。 */
    byte[] download(String url) throws IOException {
        URLConnection conn = new URL(url).openConnection();
        conn.setConnectTimeout(CONNECT_TIMEOUT_MS);
        conn.setReadTimeout(READ_TIMEOUT_MS);
        conn.setRequestProperty("User-Agent", "Mozilla/5.0");
        conn.setRequestProperty("Accept", "application/pdf,*/*");
        try (InputStream in = conn.getInputStream()) {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] buf = new byte[8192];
            int n;
            while ((n = in.read(buf)) != -1) {
                if (out.size() + n > MAX_DOWNLOAD_BYTES) {
                    throw new IOException("下载内容超过大小上限");
                }
                out.write(buf, 0, n);
            }
            byte[] bytes = out.toByteArray();
            if (!looksLikePdf(bytes)) {
                throw new IOException("链接返回的内容不是 PDF");
            }
            return bytes;
        }
    }

    /** PDF 以 %PDF- 开头（允许前面有少量空白）。 */
    static boolean looksLikePdf(byte[] bytes) {
        int i = 0;
        while (i < bytes.length && (bytes[i] == '\n' || bytes[i] == '\r')) {
            i++;
        }
        return i + 5 <= bytes.length
                && bytes[i] == '%' && bytes[i + 1] == 'P' && bytes[i + 2] == 'D'
                && bytes[i + 3] == 'F' && bytes[i + 4] == '-';
    }
}
