package com.invoice.grabber.service.download;

/**
 * 一轮下载的汇总。
 *
 * @param ok        成功个数
 * @param failed    失败个数
 * @param processed 已处理个数（成功 + 失败）；中止时小于清单长度，差额属"未处理"，**不计失败**（R22）
 * @param cancelled 是否因中止信号提前结束
 */
public record DownloadSummary(int ok, int failed, int processed, boolean cancelled) {
}
