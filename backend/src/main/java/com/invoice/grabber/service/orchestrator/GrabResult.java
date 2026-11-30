package com.invoice.grabber.service.orchestrator;

/**
 * 一轮抓取的结果，交给 {@link GrabOrchestrator} 收尾（写汇总、推 SSE、恢复按钮）。
 *
 * @param outcome  终局
 * @param ok       成功个数
 * @param fail     失败个数
 * @param skip     跳过个数
 * @param total    本轮待下载附件总数（含跳过）；未进入下载阶段为 0
 * @param processed 已处理个数；中止时小于 total，差额属"未处理"，**不计失败**（R22）
 * @param message  中止原因（可直接展示的中文短句），正常完成为 {@code null}
 */
public record GrabResult(RunOutcome outcome, int ok, int fail, int skip, int total, int processed,
        String message) {

    public static GrabResult completed(int ok, int fail, int skip, int total, int processed) {
        return new GrabResult(RunOutcome.COMPLETED, ok, fail, skip, total, processed, null);
    }

    public boolean isAborted() {
        return outcome != RunOutcome.COMPLETED;
    }
}
