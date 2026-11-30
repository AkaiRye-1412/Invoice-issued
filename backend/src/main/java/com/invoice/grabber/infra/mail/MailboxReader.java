package com.invoice.grabber.infra.mail;

import java.util.function.BooleanSupplier;
import java.util.function.IntConsumer;

/**
 * 扫描阶段读邮件头的入口（M3）。
 *
 * <p>与 {@link MailConnection} 一样是"可替换边界"：真实实现走 IMAP，
 * 单测塞内存邮箱，M3 的筛选逻辑不必连 QQ 就能验证。
 *
 * <p>约定：
 * <ul>
 *   <li><b>只读头部</b>，绝不拉正文与附件字节（01 §二 M3 取数策略）；</li>
 *   <li>时间判定以 {@link MailMessage#receivedAt()} 为准（INTERNALDATE）；
 *       服务端 SEARCH 只用来缩小候选集，最终精确到毫秒的判定在本地做；</li>
 *   <li>每扫完一批回调一次 {@code scanned}（累计已扫封数），供进度展示；</li>
 *   <li>{@code cancelled} 为真时在**批次边界**停止，返回已扫部分（R22：未处理不计失败）。</li>
 * </ul>
 */
public interface MailboxReader {

    /**
     * @param window    时间窗口，{@link ScanWindow#ALL} 表示全收
     * @param cancelled 中止信号，可为 {@code null}
     * @param scanned   进度回调（累计封数），可为 {@code null}
     */
    HeaderScan readHeaders(ScanWindow window, BooleanSupplier cancelled, IntConsumer scanned);
}
