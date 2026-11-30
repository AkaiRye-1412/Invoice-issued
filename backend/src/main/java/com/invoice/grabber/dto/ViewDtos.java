package com.invoice.grabber.dto;

import java.util.List;

/** 对外视图对象（与 04 §3 的响应结构逐字段对应）。 */
public final class ViewDtos {

    private ViewDtos() {
    }

    /** GET /api/config 的 data；授权码只给布尔值，绝不回显明文（API-05）。 */
    public record ConfigView(String mailAccount,
                             boolean hasAuthCode,
                             List<String> senders,
                             List<String> keywords,
                             Long dateFrom,
                             Long dateTo,
                             String saveDir) {
    }

    /** PUT /api/config 的 data：只回更新时间，不回显任何配置内容。 */
    public record ConfigSaved(long updatedAt) {
    }

    /** 进度快照；扫描阶段 total/current 为 0，前端不显示 x / N（Q5）。 */
    public record Progress(String stage,
                           String stageText,
                           int current,
                           int total,
                           int ok,
                           int fail,
                           int skip) {
    }

    /** 上一次运行结果；仅存内存，重启清空（04 Q3）。 */
    public record LastResult(int ok, int fail, int skip, long finishedAt, String outcome) {
    }

    /** GET /api/grab/status 的 data。 */
    public record Status(String state,
                         boolean canStart,
                         boolean canStop,
                         Progress progress,
                         LastResult lastResult) {
    }

    /** 本轮日志的一条记录。 */
    public record LogEntry(String level, String text) {
    }

    /** GET /api/grab/log 的 data。 */
    public record GrabLog(String taskId, Long finishedAt, String outcome, List<LogEntry> entries) {
    }

    /** POST /api/grab/start 的 data。 */
    public record TaskAccepted(String taskId) {
    }

    /** POST /api/grab/stop 的 data。 */
    public record StopAccepted(boolean accepting) {
    }
}
