package com.invoice.grabber.service.parse;

import java.io.IOException;
import java.io.InputStream;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.apache.pdfbox.Loader;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.text.PDFTextStripper;

/**
 * 发票 PDF 内容解析（2026-12-01 用户确认的新抓取模式）。
 *
 * <p>三件事：
 * <ol>
 *   <li><b>购买方筛选</b>：全文含「雅科贝思」才保留（购买方名称在文本里可能带全角括号，
 *       故只匹配这四个字，不做整名精确比对）；</li>
 *   <li><b>类别识别</b>：按发票正文里的行业关键词判定，如「成品油/汽油」→油票、
 *       「住宿费」→住宿、「铁路/车票」→车票、「顺丰/收派服务」→顺丰、
 *       「停车」→停车费、「通行费/过路」→过路费；</li>
 *   <li><b>金额识别</b>：优先取「（小写）¥金额」的价税合计；顺丰运单明细这类没有小写行的，
 *       取「发票总金额(元)」后的金额；最后兜底取任意 ¥ 金额中的最大值。</li>
 * </ol>
 *
 * <p>本类只读字节，不碰磁盘、不碰数据库。解析失败（非 PDF / 加密 / 无文字层）时由调用方
 * 决定按"识别不出"兜底，不让单张发票拖垮整轮。
 */
public class InvoiceParser {

    /** 目标购买方关键词：没识别到发票号码时作为兜底保留判据。 */
    public static final String BUYER_KEYWORD = InvoiceKeywords.BUYER;
    public static final String UNKNOWN_CATEGORY = "未分类";

    /**
     * 发票号码（2026-12-01 用户新规则：内容含发票号码即抓取）。
     *
     * <p>数电票 20 位、旧版电子发票 8 位。PDF 文本顺序里号码常与「发票号码」标签隔得很远：
     * 表格右列的号码会排在左列一整串标签之后（实测间隔可达 200+ 字符），所以窗口放到 400。
     * 20 位优先（数电票特征；发票里的纳税人识别号/信用代码都是 18 位，不会撞）。
     */
    private static final java.util.regex.Pattern INVOICE_NO_20 = java.util.regex.Pattern.compile(
            "发票号码[\\s\\S]{0,400}?(?<!\\d)(\\d{20})(?!\\d)");
    private static final java.util.regex.Pattern INVOICE_NO_8 = java.util.regex.Pattern.compile(
            "发票号码[\\s\\S]{0,400}?(?<!\\d)(\\d{8})(?!\\d)");
    /** 全文任意 20 位独立数字：标签窗口没命中时兜底（数电票号码的唯一性强，误判风险低）。 */
    private static final java.util.regex.Pattern ANY_20_DIGITS = java.util.regex.Pattern.compile(
            "(?<!\\d)(\\d{20})(?!\\d)");

    /** 小写标记：(小写) 之后的一段文字里，价税合计是其中最大的 ¥ 金额。 */
    private static final Pattern SMALL_MARK = Pattern.compile("[（(]小写[）)]");
    private static final Pattern ANY_YEN = Pattern.compile("[¥￥]\\s*([\\d,]+\\.\\d{1,2})");
    private static final Pattern TOTAL_AMOUNT = Pattern.compile(
            "发票总金额\\s*\\(?元\\)?\\s*[^\\d]*([\\d,]+\\.\\d{1,2})");
    private static final Pattern SUMMARY_AMOUNT = Pattern.compile(
            "(?:消费合计|付款合计|金额合计|合计含税金额|价税合计|合计金额|金额总计|合计)\\s*[：:]?\\s*[¥￥]?\\s*([\\d,]+\\.\\d{1,2})");

    /** 类别 → 正文关键词（任一命中即可），顺序即优先级。 */
    private static final List<CategoryRule> CATEGORY_RULES = List.of(
            new CategoryRule("顺丰", List.of("顺丰", "收派服务")),
            new CategoryRule("住宿", List.of("住宿费", "住宿服务")),
            new CategoryRule("油票", List.of("成品油", "汽油", "柴油", "乙醇汽油")),
            new CategoryRule("车票", List.of("铁路", "车票", "客票", "火车票", "高铁")),
            new CategoryRule("停车费", List.of("停车费", "停车服务")),
            new CategoryRule("过路费", List.of("通行费", "过路费", "高速公路通行")),
            new CategoryRule("交通费", List.of("交通费", "交通服务", "交通运输", "客运服务",
                    "网约车", "打车", "出租车", "地铁", "公交")),
            new CategoryRule("餐饮费", List.of("餐饮", "餐费", "烤肉", "饭店", "餐饮服务",
                    "食品", "餐厅")),
            new CategoryRule("通信费", List.of("通信服务费", "电信服务", "话费")));

    /**
     * 顺丰运单明细的特征串：这类 PDF 是发票的附属明细，不是发票本体，用户要求不抓取。
     * 判定必须同时满足「顺丰」类 + 该特征，避免误伤正文恰好提到"明细"的其他发票。
     */
    private static final String SF_DETAIL_MARKER = "运单明细";

    /** 解析已完成读取的 PDF 字节。 */
    public InvoiceInfo parse(byte[] pdfBytes) throws IOException {
        String text;
        try (PDDocument doc = Loader.loadPDF(pdfBytes)) {
            text = new PDFTextStripper().getText(doc);
        }
        String category = categoryOf(text);
        String skipReason = null;
        if ("顺丰".equals(category) && text.contains(SF_DETAIL_MARKER)) {
            skipReason = "顺丰运单明细（非发票本体）";
        }
        return InvoiceInfo.of(text, invoiceNoOf(text), text.contains(BUYER_KEYWORD),
                category, amountOf(text), skipReason);
    }

    /** 从全文提取发票号码；没有返回 {@code null}。 */
    static String invoiceNoOf(String text) {
        if (text == null || text.isBlank()) {
            return null;
        }
        Matcher twenty = INVOICE_NO_20.matcher(text);
        if (twenty.find()) {
            return twenty.group(1);
        }
        Matcher eight = INVOICE_NO_8.matcher(text);
        if (eight.find()) {
            return eight.group(1);
        }
        // 标签离号码太远（超过窗口）时，全文 20 位数字兜底：发票里 20 位纯数字基本只有号码
        Matcher any = ANY_20_DIGITS.matcher(text);
        return any.find() ? any.group(1) : null;
    }

    /**
     * 解析一个流：PDFBox 3 的 Loader 只接受 byte[]，故先读尽。
     * 调用方负责关闭传进来的流。
     */
    public InvoiceInfo parse(InputStream in) throws IOException {
        return parse(in.readAllBytes());
    }

    /** 正文为空或解析不出文字时返回 {@code 未分类}。 */
    static String categoryOf(String text) {
        if (text == null || text.isBlank()) {
            return UNKNOWN_CATEGORY;
        }
        for (CategoryRule rule : CATEGORY_RULES) {
            for (String keyword : rule.keywords()) {
                if (text.contains(keyword)) {
                    return rule.label();
                }
            }
        }
        return UNKNOWN_CATEGORY;
    }

    static String amountOf(String text) {
        if (text == null || text.isBlank()) {
            return null;
        }
        // （小写）后一段内的最大 ¥ 金额即价税合计：PDF 文本顺序里它常排在"金额/税额"之后，
        // 且价税合计 ≥ 不含税金额、> 税额，取最大即可避开 ¥0.71 这类税额。
        Matcher small = SMALL_MARK.matcher(text);
        if (small.find()) {
            int from = small.end();
            int to = Math.min(text.length(), from + 160);
            String inWindow = maxYenAmount(text.substring(from, to));
            if (inWindow != null) {
                return inWindow;
            }
        }
        String total = firstGroup(TOTAL_AMOUNT, text);
        if (total != null) {
            return total;
        }
        String summary = firstGroup(SUMMARY_AMOUNT, text);
        if (summary != null) {
            return summary;
        }
        return maxYenAmount(text);
    }

    private static String firstGroup(Pattern pattern, String text) {
        Matcher m = pattern.matcher(text);
        return m.find() ? m.group(1).replace(",", "") : null;
    }

    private static String maxYenAmount(String text) {
        Matcher m = ANY_YEN.matcher(text);
        String best = null;
        double bestValue = -1;
        while (m.find()) {
            String value = m.group(1).replace(",", "");
            try {
                double parsed = Double.parseDouble(value);
                if (parsed > bestValue) {
                    bestValue = parsed;
                    best = value;
                }
            } catch (NumberFormatException ignored) {
                // 正则已限数字，理论上不会发生
            }
        }
        return best;
    }

    private record CategoryRule(String label, List<String> keywords) {
    }
}
