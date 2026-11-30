package com.invoice.grabber.service.orchestrator;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.invoice.grabber.common.BizException;
import com.invoice.grabber.common.ErrorCode;
import com.invoice.grabber.dto.ViewDtos;

import jakarta.annotation.PreDestroy;

/**
 * M6 抓取编排：状态机、任务互斥、进度推送、中止信号、汇总与日志。
 *
 * <p><b>当前为 M0 骨架版本</b>：用模拟阶段与模拟计数打通"前端 → HTTP → SSE → 汇总"链路，
 * <b>不连接邮箱、不写文件、不查库</b>。M1–M6 落地时把 {@link #runSkeleton()} 换成
 * 真实的 预检 → 连接 → 扫描 → 下载 → 落盘 流程，状态机与事件契约保持不变。
 *
 * <p>已落地的契约要点：
 * <ul>
 *   <li>同一时间只允许一个任务，重复 start → {@code 6001}（409）</li>
 *   <li>{@code SseEmitter(0L)} 不超时，15s 心跳，最多 1 个连接（IC3）</li>
 *   <li>中止检查点在每个阶段/每个附件开始前，正在处理的不打断（R22 / 01 §二 M4）</li>
 *   <li>三种中止统一走 {@link #finish(String)}，收尾逻辑只有一份（D4）</li>
 * </ul>
 */
@Service
public class GrabOrchestrator {

    private static final Logger log = LoggerFactory.getLogger("app.business");
    private static final Logger sys = LoggerFactory.getLogger(GrabOrchestrator.class);
    private static final int HEARTBEAT_SECONDS = 15;

    private final ObjectMapper json;

    private final ExecutorService worker = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "grab-worker");
        t.setDaemon(true);
        return t;
    });

    private final ScheduledExecutorService heartbeat = Executors.newSingleThreadScheduledExecutor(r -> {
        Thread t = new Thread(r, "sse-heartbeat");
        t.setDaemon(true);
        return t;
    });

    private final AtomicReference<GrabState> state = new AtomicReference<>(GrabState.IDLE);
    private final AtomicBoolean stopRequested = new AtomicBoolean(false);
    private final Object emitLock = new Object();
    private final List<ViewDtos.LogEntry> entries = Collections.synchronizedList(new ArrayList<>());

    private volatile SseEmitter emitter;
    private volatile String taskId;
    private volatile ViewDtos.Progress progress;
    private volatile ViewDtos.LastResult lastResult;
    private volatile long finishedAt;

    public GrabOrchestrator(ObjectMapper json) {
        this.json = json;
        this.heartbeat.scheduleAtFixedRate(this::sendHeartbeat, HEARTBEAT_SECONDS, HEARTBEAT_SECONDS,
                TimeUnit.SECONDS);
    }

    @PreDestroy
    void shutdown() {
        heartbeat.shutdownNow();
        worker.shutdownNow();
    }

    // ------------------------------------------------------------------ SSE

    /** 订阅进度流。新连接会顶掉旧连接（IC3：最多 1 个）。 */
    public SseEmitter subscribe() {
        SseEmitter created = new SseEmitter(0L);
        created.onTimeout(() -> clear(created));
        created.onCompletion(() -> clear(created));
        created.onError(e -> clear(created));
        synchronized (emitLock) {
            if (emitter != null) {
                try {
                    emitter.complete();
                } catch (RuntimeException ignored) {
                    // 旧连接已断开，忽略
                }
            }
            emitter = created;
        }
        GrabState current = state.get();
        if (current != GrabState.IDLE) {
            send(created, "stage", Map.of("stage", current.name(), "stageText", current.getText()));
        }
        return created;
    }

    private void sendHeartbeat() {
        SseEmitter e = emitter;
        if (e == null) {
            return;
        }
        try {
            synchronized (emitLock) {
                e.send(SseEmitter.event().comment("ping"));
            }
        } catch (Exception ex) {
            clear(e);
        }
    }

    private void emit(String event, Object payload) {
        SseEmitter e = emitter;
        if (e == null) {
            return;
        }
        send(e, event, payload);
    }

    private void send(SseEmitter e, String event, Object payload) {
        try {
            String data = json.writeValueAsString(payload);
            synchronized (emitLock) {
                e.send(SseEmitter.event().name(event).data(data));
            }
        } catch (IOException | IllegalStateException ex) {
            clear(e);
        }
    }

    private void clear(SseEmitter e) {
        if (emitter == e) {
            emitter = null;
        }
    }

    // --------------------------------------------------------------- status

    public ViewDtos.Status status() {
        GrabState s = state.get();
        return new ViewDtos.Status(s.name(), s.isCanStart(), s.isCanStop(),
                s == GrabState.IDLE ? null : progress, lastResult);
    }

    // ---------------------------------------------------------------- start

    public String start() {
        if (!state.compareAndSet(GrabState.IDLE, GrabState.PRECHECK)) {
            throw new BizException(ErrorCode.TASK_RUNNING, ErrorCode.messageOf(ErrorCode.TASK_RUNNING),
                    HttpStatus.CONFLICT);
        }
        stopRequested.set(false);
        entries.clear();
        lastResult = null;
        finishedAt = 0L;
        taskId = "grab-" + System.currentTimeMillis();
        progress = new ViewDtos.Progress(GrabState.PRECHECK.name(), GrabState.PRECHECK.getText(), 0, 0, 0, 0, 0);
        log.info("[本轮开始] taskId={}（M0 模拟链路：未连接邮箱、未写文件）", taskId);
        worker.submit(this::runSkeleton);
        return taskId;
    }

    /** 停止：只置信号，立即返回；真正的收尾在 worker 的阶段边界发生（R22）。 */
    public void stop() {
        GrabState s = state.get();
        if (s == GrabState.IDLE || s == GrabState.FINISHING) {
            throw new BizException(ErrorCode.NO_TASK_TO_STOP, ErrorCode.messageOf(ErrorCode.NO_TASK_TO_STOP));
        }
        stopRequested.set(true);
        log.info("[停止请求] 将在当前阶段边界退出，已完成部分保留");
    }

    // ------------------------------------------------------------------ log

    public ViewDtos.GrabLog log() {
        if (taskId == null) {
            throw new BizException(ErrorCode.NO_LOG, ErrorCode.messageOf(ErrorCode.NO_LOG));
        }
        List<ViewDtos.LogEntry> copy;
        synchronized (entries) {
            copy = List.copyOf(entries);
        }
        return new ViewDtos.GrabLog(taskId, finishedAt == 0L ? null : finishedAt,
                lastResult == null ? null : lastResult.outcome(), copy);
    }

    // ------------------------------------------------------ M0 模拟执行体

    private void runSkeleton() {
        try {
            stage(GrabState.PRECHECK);
            sleep(300);
            if (stopRequested.get()) {
                finish("USER_STOPPED");
                return;
            }
            stage(GrabState.CONNECTING);
            sleep(500);
            if (stopRequested.get()) {
                finish("USER_STOPPED");
                return;
            }
            stage(GrabState.SCANNING);
            sleep(900);
            if (stopRequested.get()) {
                finish("USER_STOPPED");
                return;
            }

            int total = 5;
            stage(GrabState.DOWNLOADING);
            progress = new ViewDtos.Progress(GrabState.DOWNLOADING.name(), GrabState.DOWNLOADING.getText(),
                    0, total, 0, 0, 0);
            for (int i = 1; i <= total; i++) {
                if (stopRequested.get()) {
                    finish("USER_STOPPED");
                    return;
                }
                sleep(350);
                countOne(i, total);
                emit("count", counts());
            }
            finish("COMPLETED");
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            finish("USER_STOPPED");
        } catch (RuntimeException e) {
            sys.error("抓取流程异常中止", e);
            finish("DISCONNECTED");
        }
    }

    /** 模拟单条结果：第 3 条失败、第 4 条跳过，其余成功。 */
    private void countOne(int index, int total) {
        ViewDtos.Progress p = progress;
        int ok = p.ok();
        int fail = p.fail();
        int skip = p.skip();
        String level;
        String text;
        if (index == 3) {
            fail++;
            level = "fail";
            text = "[失败] 示例附件3.pdf → 下载失败，下轮自动重试";
        } else if (index == 4) {
            skip++;
            level = "skip";
            text = "[跳过] 示例附件4.pdf → 本地记录已存在";
        } else {
            ok++;
            level = "ok";
            text = "[成功] 示例附件" + index + ".pdf → 已保存 2026/11/示例附件" + index + ".pdf";
        }
        progress = new ViewDtos.Progress(GrabState.DOWNLOADING.name(), GrabState.DOWNLOADING.getText(),
                index, total, ok, fail, skip);
        entries.add(new ViewDtos.LogEntry(level, text));
        log.info(text);
    }

    private void stage(GrabState next) {
        state.set(next);
        ViewDtos.Progress p = progress;
        progress = new ViewDtos.Progress(next.name(), next.getText(),
                p == null ? 0 : p.current(), p == null ? 0 : p.total(),
                p == null ? 0 : p.ok(), p == null ? 0 : p.fail(), p == null ? 0 : p.skip());
        emit("stage", Map.of("stage", next.name(), "stageText", next.getText()));
    }

    /** 统一收尾：三种中止 + 正常完成都走这里（D4）。 */
    private void finish(String outcome) {
        state.set(GrabState.FINISHING);
        emit("stage", Map.of("stage", GrabState.FINISHING.name(), "stageText", GrabState.FINISHING.getText()));

        ViewDtos.Progress p = progress;
        int ok = p == null ? 0 : p.ok();
        int fail = p == null ? 0 : p.fail();
        int skip = p == null ? 0 : p.skip();
        int total = p == null ? 0 : p.total();
        int processed = p == null ? 0 : p.current();

        if (!"COMPLETED".equals(outcome) && total > processed) {
            entries.add(new ViewDtos.LogEntry("info",
                    "[未处理] 剩余 " + (total - processed) + " 个 PDF 本轮跳过，下次运行自动补上"));
        }
        entries.add(new ViewDtos.LogEntry("info",
                "[汇总] 成功 " + ok + "，失败 " + fail + "，跳过 " + skip));

        finishedAt = System.currentTimeMillis();
        lastResult = new ViewDtos.LastResult(ok, fail, skip, finishedAt, outcome);
        if ("COMPLETED".equals(outcome)) {
            emit("done", Map.of("ok", ok, "fail", fail, "skip", skip, "finishedAt", finishedAt));
        } else {
            emit("aborted", Map.of("reason", outcome, "ok", ok, "fail", fail, "skip", skip));
        }
        log.info("[本轮结束] outcome={} 成功 {} / 失败 {} / 跳过 {}", outcome, ok, fail, skip);

        SseEmitter e = emitter;
        if (e != null) {
            try {
                e.complete();
            } catch (RuntimeException ignored) {
                // 已断开
            }
            clear(e);
        }
        progress = null;
        state.set(GrabState.IDLE);
    }

    private Map<String, Object> counts() {
        ViewDtos.Progress p = progress;
        return Map.of("current", p.current(), "total", p.total(), "ok", p.ok(), "fail", p.fail(), "skip", p.skip());
    }

    private void sleep(long millis) throws InterruptedException {
        Thread.sleep(millis);
    }
}
