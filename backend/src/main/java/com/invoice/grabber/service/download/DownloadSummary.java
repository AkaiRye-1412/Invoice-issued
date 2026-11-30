package com.invoice.grabber.service.download;

/**
 * 一轮下载的汇总。
 *
 * @param ok        真正写盘成功的个数
 * @param duplicate 内容重复、复用了盘上已有文件的个数（计入"跳过"）
 * @param failed    失败个数
 * @param processed 已处理个数（成功 + 重复 + 失败）；中止时小于清单长度，差额属"未处理"，**不计失败**（R22）
 * @param cancelled 是否因中止信号提前结束
 */
public record DownloadSummary(int ok, int duplicate, int failed, int processed, boolean cancelled) {
}
