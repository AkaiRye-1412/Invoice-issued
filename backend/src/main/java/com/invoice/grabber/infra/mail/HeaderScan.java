package com.invoice.grabber.infra.mail;

import java.util.List;

/**
 * 一次头部扫描的产出。
 *
 * @param messages  扫到的邮件摘要（只含头部与附件元数据，不含正文）
 * @param scanned   实际扫描封数（中止时为已扫部分）
 * @param cancelled 是否因外部中止而提前结束；{@code true} 时 {@code messages} 只是部分结果
 */
public record HeaderScan(List<MailMessage> messages, int scanned, boolean cancelled) {

    public HeaderScan {
        messages = messages == null ? List.of() : List.copyOf(messages);
    }

    public static HeaderScan empty() {
        return new HeaderScan(List.of(), 0, false);
    }
}
