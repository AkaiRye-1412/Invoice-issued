package com.invoice.grabber.infra.mail;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.LocalDate;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.util.Date;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * 服务端 SEARCH 的日期必须是"候选集"而不是"最终判定"——放宽的量算错就会漏邮件。
 */
class ScanWindowTest {

    private static final ZoneId SHANGHAI = ZoneId.of("Asia/Shanghai");

    private static long millis(String isoLocal) {
        return ZonedDateTime.parse(isoLocal + "+08:00").toInstant().toEpochMilli();
    }

    private static LocalDate date(Date date) {
        return LocalDate.ofInstant(date.toInstant(), SHANGHAI);
    }

    @Test
    @DisplayName("SINCE 取起始日再往前 1 天")
    void sinceWidenedOneDay() {
        ScanWindow window = ScanWindow.of(millis("2026-11-10T00:00:00"), null);

        assertEquals(LocalDate.of(2026, 11, 9), date(window.searchSince(SHANGHAI)));
        assertNull(window.searchBefore(SHANGHAI));
    }

    @Test
    @DisplayName("BEFORE 取结束日再往后 2 天（BEFORE 本身不含当日）")
    void beforeWidenedTwoDays() {
        ScanWindow window = ScanWindow.of(null, millis("2026-11-30T23:59:59.999"));

        assertNull(window.searchSince(SHANGHAI));
        assertEquals(LocalDate.of(2026, 12, 2), date(window.searchBefore(SHANGHAI)));
    }

    @Test
    @DisplayName("两端都有时同时放宽")
    void bothEnds() {
        ScanWindow window = ScanWindow.of(millis("2026-11-10T00:00:00"), millis("2026-11-30T23:59:59.999"));

        assertEquals(LocalDate.of(2026, 11, 9), date(window.searchSince(SHANGHAI)));
        assertEquals(LocalDate.of(2026, 12, 2), date(window.searchBefore(SHANGHAI)));
    }

    @Test
    @DisplayName("不限时间时不发 SEARCH 日期条件")
    void unbounded() {
        assertTrue(ScanWindow.ALL.unbounded());
        assertNull(ScanWindow.ALL.searchSince(SHANGHAI));
        assertNull(ScanWindow.ALL.searchBefore(SHANGHAI));
        assertEquals(ScanWindow.ALL, ScanWindow.of(null, null));
    }
}
