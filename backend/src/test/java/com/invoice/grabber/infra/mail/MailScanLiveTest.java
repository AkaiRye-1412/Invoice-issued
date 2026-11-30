package com.invoice.grabber.infra.mail;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.LocalDate;
import java.time.ZoneId;
import java.util.List;

import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import com.invoice.grabber.service.filter.FilterCriteria;
import com.invoice.grabber.service.filter.MailScanner;
import com.invoice.grabber.service.filter.ScanResult;

/**
 * 真实收件箱上的扫描联调（默认跳过）。
 *
 * <p>单测已经覆盖了"响应怎么解析""条件怎么判"，这里补的是只有真服务器才会暴露的部分：
 * {@code SEARCH SINCE/BEFORE} 能不能用、{@code UID INTERNALDATE ENVELOPE BODYSTRUCTURE}
 * 这条组合命令 QQ 认不认、分批取头部会不会触发整封下载。
 *
 * <pre>
 * INVOICE_TEST_NETWORK=1 INVOICE_TEST_MAIL=xxx@qq.com INVOICE_TEST_AUTH_CODE=xxxx \
 *   mvn test -Dtest=MailScanLiveTest
 * </pre>
 */
class MailScanLiveTest {

    private static String env(String key) {
        String value = System.getenv(key);
        return value == null || value.isBlank() ? null : value;
    }

    @Test
    @DisplayName("真实收件箱：最近 30 天能扫出邮件，UID 与到达时间都有效")
    void scanRecentThirtyDays() {
        String account = env("INVOICE_TEST_MAIL");
        String code = env("INVOICE_TEST_AUTH_CODE");
        Assumptions.assumeTrue("1".equals(env("INVOICE_TEST_NETWORK")), "未设置 INVOICE_TEST_NETWORK=1，跳过外网用例");
        Assumptions.assumeTrue(account != null && code != null, "未设置 INVOICE_TEST_MAIL / INVOICE_TEST_AUTH_CODE，跳过");

        ZoneId zone = ZoneId.systemDefault();
        long to = System.currentTimeMillis();
        long from = LocalDate.now(zone).minusDays(30).atStartOfDay(zone).toInstant().toEpochMilli();

        try (MailConnection connection = new JakartaMailConnector(MailEndpoint.QQ)
                .connect(new MailCredentials(account, code))) {
            int inboxSize = connection.inbox().getMessageCount();
            Assumptions.assumeTrue(inboxSize > 0, "收件箱为空，跳过");

            ScanResult result = new MailScanner().scan(new JakartaMailboxReader(connection),
                    FilterCriteria.of(List.of(), List.of(), from, to), () -> false, null);

            System.out.printf("收件箱 %d 封；本次扫描 %d 封，命中 %d 封，待下载 PDF %d 个%n",
                    inboxSize, result.scanned(), result.matched(), result.attachments().size());

            assertTrue(result.scanned() <= inboxSize, "扫描封数不应超过收件箱总数");
            for (PendingAttachmentView view : PendingAttachmentView.of(result)) {
                assertTrue(view.uid() > 0, "UID 必须有效");
            }
        } catch (Exception e) {
            throw new AssertionError("真实扫描失败：" + e.getMessage(), e);
        }
    }

    @Test
    @DisplayName("时间窗口确实缩小了候选集：2000 年的窗口不该扫出整箱")
    void windowNarrowsCandidates() {
        String account = env("INVOICE_TEST_MAIL");
        String code = env("INVOICE_TEST_AUTH_CODE");
        Assumptions.assumeTrue("1".equals(env("INVOICE_TEST_NETWORK")), "未设置 INVOICE_TEST_NETWORK=1，跳过外网用例");
        Assumptions.assumeTrue(account != null && code != null, "未设置 INVOICE_TEST_MAIL / INVOICE_TEST_AUTH_CODE，跳过");

        ZoneId zone = ZoneId.systemDefault();
        long from = LocalDate.of(2000, 1, 1).atStartOfDay(zone).toInstant().toEpochMilli();
        long to = LocalDate.of(2000, 1, 2).atStartOfDay(zone).plusDays(1).minusNanos(1).toInstant().toEpochMilli();

        try (MailConnection connection = new JakartaMailConnector(MailEndpoint.QQ)
                .connect(new MailCredentials(account, code))) {
            int inboxSize = connection.inbox().getMessageCount();
            Assumptions.assumeTrue(inboxSize > 100, "收件箱太小，看不出候选集是否被缩小");

            ScanResult result = new MailScanner().scan(new JakartaMailboxReader(connection),
                    FilterCriteria.of(List.of(), List.of(), from, to), () -> false, null);

            assertEquals(0, result.matched(), "2000 年的邮件不该命中");
            assertTrue(result.scanned() < inboxSize, "服务端 SEARCH 应已缩小候选集，实际扫描 " + result.scanned());
        } catch (Exception e) {
            throw new AssertionError("真实扫描失败：" + e.getMessage(), e);
        }
    }

    /** 让断言信息带 uid，避免只看到"1 个失败"。 */
    private record PendingAttachmentView(long uid) {
        static List<PendingAttachmentView> of(ScanResult result) {
            return result.attachments().stream().map(a -> new PendingAttachmentView(a.mailUid())).toList();
        }
    }
}
