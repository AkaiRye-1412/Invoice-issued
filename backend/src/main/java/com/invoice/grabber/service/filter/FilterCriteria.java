package com.invoice.grabber.service.filter;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;

/**
 * 三类筛选条件的归一化结果（M3）。
 *
 * <p>只表示"规则"，不含任何配置存储细节；由 {@code ConfigService} 读出配置后构造。
 * 构造时统一去空白、去空项、去重（保序），避免"界面里多打了个空格就永远筛不出东西"。
 *
 * @param senders  发件人地址白名单；空列表 = 不限
 * @param keywords 主题关键词；空列表 = 不限
 * @param from     到达时间下界（毫秒，含）；{@code null} = 不限
 * @param to       到达时间上界（毫秒，含）；{@code null} = 不限
 */
public record FilterCriteria(List<String> senders, List<String> keywords, Long from, Long to) {

    public FilterCriteria {
        senders = normalize(senders);
        keywords = normalize(keywords);
    }

    /** 全空 = 全收（R7）。 */
    public static FilterCriteria all() {
        return new FilterCriteria(List.of(), List.of(), null, null);
    }

    public static FilterCriteria of(List<String> senders, List<String> keywords, Long from, Long to) {
        return new FilterCriteria(senders, keywords, from, to);
    }

    private static List<String> normalize(List<String> items) {
        if (items == null || items.isEmpty()) {
            return List.of();
        }
        LinkedHashSet<String> set = new LinkedHashSet<>();
        for (String item : items) {
            if (item == null) {
                continue;
            }
            String trimmed = item.trim();
            if (!trimmed.isEmpty()) {
                set.add(trimmed);
            }
        }
        return List.copyOf(new ArrayList<>(set));
    }
}
