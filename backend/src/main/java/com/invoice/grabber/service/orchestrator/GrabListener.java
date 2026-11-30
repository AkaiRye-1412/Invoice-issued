package com.invoice.grabber.service.orchestrator;

/**
 * 一轮抓取对外暴露的进度回调（M6）。
 *
 * <p>存在的理由：编排逻辑（{@link GrabRunner}）要能在没有 Spring、没有 SSE、没有数据库
 * 的情况下跑单测。它只负责"发生了什么"，至于推给前端、写进内存日志、更新状态机，
 * 都是{@link GrabOrchestrator} 的事。
 *
 * <p>实现方必须容忍回调发生在工作线程上（不是请求线程）。
 */
public interface GrabListener {

    /** 阶段变更。{@code PRECHECK / CONNECTING / SCANNING / DOWNLOADING} 会各来一次。 */
    void onStage(GrabState stage);

    /** 计数变化；下载阶段每处理一个附件（含跳过）一次，进入下载阶段时先发一次初值。 */
    void onProgress(GrabCounters counters);

    /**
     * 一条本轮日志。
     *
     * @param level {@code ok / fail / skip / info}，与前端日志弹层的着色对应
     */
    void onLog(String level, String text);
}
