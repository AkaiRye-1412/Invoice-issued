package com.invoice.grabber.service.orchestrator;

/**
 * 下载阶段四个计数的快照（对应 SSE 的 {@code count} 事件载荷）。
 *
 * @param current 已处理个数（成功 + 失败 + 跳过），进度条分子
 * @param total   本轮待下载附件总数（含跳过），进度条分母；扫描阶段为 0
 * @param ok      成功
 * @param fail    失败
 * @param skip    跳过（本地记录已存在）
 */
public record GrabCounters(int current, int total, int ok, int fail, int skip) {

    public static GrabCounters empty() {
        return new GrabCounters(0, 0, 0, 0, 0);
    }
}
