package com.invoice.grabber.infra.mail;

import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.Date;

/**
 * 扫描的时间窗口（毫秒，闭区间），由配置的起止日期直接映射而来。
 *
 * <p>两端都可为 {@code null}（表示不限）。窗口本身**不做时区换算**——配置里已经是
 * "本机时区当天 00:00:00.000 / 23:59:59.999"（03 §3.1），这里只负责把它翻译成
 * 服务端 SEARCH 的日期。
 *
 * <p><b>向两侧各放宽</b>：IMAP {@code SINCE}/{@code BEFORE} 只按"日"比较，且用的是
 * **服务器时区**；客户端如果按本机时区精确到毫秒去筛，两边时区一差就可能漏掉边界邮件。
 * 所以服务端只用来"缩小候选集"，放宽 1–2 天；真正的判定在本地按毫秒做（{@link MailMessage#receivedAt()}）。
 */
public record ScanWindow(Long fromMillis, Long toMillis) {

    /** 不限时间（全收）。 */
    public static final ScanWindow ALL = new ScanWindow(null, null);

    public static ScanWindow of(Long fromMillis, Long toMillis) {
        return fromMillis == null && toMillis == null ? ALL : new ScanWindow(fromMillis, toMillis);
    }

    public boolean unbounded() {
        return fromMillis == null && toMillis == null;
    }

    /** SEARCH 的 `SINCE`（含该日）：起始日再往前放 1 天；{@code null} = 不限。 */
    public Date searchSince(ZoneId zone) {
        if (fromMillis == null) {
            return null;
        }
        LocalDate day = LocalDate.ofInstant(Instant.ofEpochMilli(fromMillis), zone).minusDays(1);
        return Date.from(day.atStartOfDay(zone).toInstant());
    }

    /** SEARCH 的 `BEFORE`（**不含**该日）：结束日再往后放 2 天；{@code null} = 不限。 */
    public Date searchBefore(ZoneId zone) {
        if (toMillis == null) {
            return null;
        }
        LocalDate day = LocalDate.ofInstant(Instant.ofEpochMilli(toMillis), zone).plusDays(2);
        return Date.from(day.atStartOfDay(zone).toInstant());
    }
}
