package com.invoice.grabber.service.orchestrator;

/** 一轮抓取的终局（对应 API-43 的 {@code aborted.reason} 与 {@code done}）。 */
public enum RunOutcome {

    /** 正常跑完（含"一个 PDF 都没筛到"这种空轮）。 */
    COMPLETED,
    /** 用户点了停止（R22）。 */
    USER_STOPPED,
    /** 连接失败或中途失效（R20），含授权码失效、断网、超时。 */
    DISCONNECTED,
    /** 预检失败：保存目录未设置或不可写（R23）。此时还没连邮箱。 */
    PRECHECK_FAIL
}
