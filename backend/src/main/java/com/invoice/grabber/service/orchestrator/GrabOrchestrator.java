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
import com.invoice.grabber.infra.mail.MailConnector;
import com.invoice.grabber.service.config.ConfigService;
import com.invoice.grabber.service.config.GrabSettings;

import jakarta.annotation.PreDestroy;

/**
 * M6 抓取编排：状态机、任务互斥、进度推送、中止信号、汇总与日志。
 *
 * <p>真正的抓取链路在 {@link GrabRunner}（预检 → 连接 → 扫描 → 去重 → 下载 → 写记录），
 * 本类只做四件"需要状态"的事：
 * <ol>
 *   <li><b>互斥</b>：同一时间只允许一个任务，重复 start → {@code 6001}（409）；</li>
 *   <li><b>状态机</b>：{@link GrabState} 的所有转移都在这里发生，其余模块无状态；</li>
 *   <li><b>推送</b>：{@code SseEmitter(0L)} 不超时、15s 心跳、最多 1 个连接（IC3）；</li>
 *   <li><b>收尾</b>：三种中止与正常完成统一走 {@link #finish(GrabResult)}，逻辑只有一份（D4）。</li>
 * </ol>
 *
 * <p><b>同步拒绝 vs 异步中止</b>（04 §3.5）：配置缺失 {@code 2003}、密文解不开 {@code 3003}
 * 在 {@code start} 时就同步返回（此时还没进状态机，不占用任务位）；保存目录不可用
 * {@code 5001}、连接失败 {@code 3001/3002} 则在任务内发生，走 SSE 的 {@code aborted}。
 */
@Service
public class GrabOrchestrator {

    private static final Logger log = LoggerFactory.getLogger("app.business");
    private static final Logger sys = LoggerFactory.getLogger(GrabOrchestrator.class);
    private static final int HEARTBEAT_SECONDS = 15;

    private final ObjectMapper json;
    private final ConfigService configService;
    private final GrabRunner runner;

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

    private final GrabListener listener = new GrabListener() {
        @Override
        public void onStage(GrabState next) {
            stage(next);
        }

        @Override
        public void onProgress(GrabCounters counters) {
            updateCounts(counters);
        }

        @Override
        public void onLog(String level, String text) {
            entries.add(new ViewDtos.LogEntry(level, text));
        }
    };

    private volatile SseEmitter emitter;
    private volatile String taskId;
    private volatile ViewDtos.Progress progress;
    private volatile ViewDtos.LastResult lastResult;
    private volatile long finishedAt;

    public GrabOrchestrator(ObjectMapper json, ConfigService configService,
            MailConnector connector, GrabRecordStore recordStore) {
        this.json = json;
        this.configService = configService;
        this.runner = new GrabRunner(connector, recordStore);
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
            ViewDtos.Progress p = progress;
            if (p != null && current == GrabState.DOWNLOADING) {
                send(created, "count", Map.of("current", p.current(), "total", p.total(),
                        "ok", p.ok(), "fail", p.fail(), "skip", p.skip()));
            }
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

    /**
     * 开始一轮抓取。
     *
     * <p>顺序有讲究：先抢状态位（保证并发下只有一个赢家），再读配置快照；
     * 快照失败（{@code 2003/3003}）是同步拒绝，必须把状态位还回去，
     * 否则界面会卡在"抓取中"且再也点不动开始。
     */
    public String start() {
        if (!state.compareAndSet(GrabState.IDLE, GrabState.PRECHECK)) {
            throw new BizException(ErrorCode.TASK_RUNNING, ErrorCode.messageOf(ErrorCode.TASK_RUNNING),
                    HttpStatus.CONFLICT);
        }
        try {
            GrabSettings settings = configService.loadSettings();
            stopRequested.set(false);
            entries.clear();
            lastResult = null;
            finishedAt = 0L;
            taskId = "grab-" + System.currentTimeMillis();
            progress = new ViewDtos.Progress(GrabState.PRECHECK.name(), GrabState.PRECHECK.getText(),
                    0, 0, 0, 0, 0);
            log.info("[本轮开始] taskId={} 保存目录={}", taskId, settings.saveDir());
            worker.submit(() -> run(settings));
            return taskId;
        } catch (RuntimeException e) {
            state.set(GrabState.IDLE);
            throw e;
        }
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

    // -------------------------------------------------------------- 执行体

    private void run(GrabSettings settings) {
        GrabResult result;
        try {
            result = runner.run(settings, stopRequested::get, listener);
        } catch (Throwable t) {
            // GrabRunner 内部已兜住常规异常；这里防的是 Error 级问题，不能让状态机卡死
            sys.error("抓取流程异常中止", t);
            result = fallback();
        }
        finish(result);
    }

    /** 兜底结果：用最近的进度快照构造，至少让界面能恢复按钮。 */
    private GrabResult fallback() {
        ViewDtos.Progress p = progress;
        if (p == null) {
            return new GrabResult(RunOutcome.DISCONNECTED, 0, 0, 0, 0, 0, "抓取过程中出现未预期错误，请查看日志");
        }
        return new GrabResult(RunOutcome.DISCONNECTED, p.ok(), p.fail(), p.skip(), p.total(), p.current(),
                "抓取过程中出现未预期错误，请查看日志");
    }

    private void stage(GrabState next) {
        state.set(next);
        ViewDtos.Progress p = progress;
        progress = new ViewDtos.Progress(next.name(), next.getText(),
                p == null ? 0 : p.current(), p == null ? 0 : p.total(),
                p == null ? 0 : p.ok(), p == null ? 0 : p.fail(), p == null ? 0 : p.skip());
        emit("stage", Map.of("stage", next.name(), "stageText", next.getText()));
    }

    private void updateCounts(GrabCounters c) {
        GrabState s = state.get();
        progress = new ViewDtos.Progress(s.name(), s.getText(),
                c.current(), c.total(), c.ok(), c.fail(), c.skip());
        emit("count", Map.of("current", c.current(), "total", c.total(),
                "ok", c.ok(), "fail", c.fail(), "skip", c.skip()));
    }

    /** 统一收尾：三种中止 + 正常完成都走这里（D4）。 */
    private void finish(GrabResult result) {
        state.set(GrabState.FINISHING);
        emit("stage", Map.of("stage", GrabState.FINISHING.name(), "stageText", GrabState.FINISHING.getText()));

        int ok = result.ok();
        int fail = result.fail();
        int skip = result.skip();
        int total = result.total();
        int processed = result.processed();

        if (result.message() != null && !result.message().isBlank()) {
            entries.add(new ViewDtos.LogEntry("info", "[中止] " + result.message()));
        }
        if (result.isAborted() && total > processed) {
            entries.add(new ViewDtos.LogEntry("info",
                    "[未处理] 剩余 " + (total - processed) + " 个 PDF 本轮跳过，下次运行自动补上"));
        }
        entries.add(new ViewDtos.LogEntry("info", "[汇总] 成功 " + ok + "，失败 " + fail + "，跳过 " + skip));

        finishedAt = System.currentTimeMillis();
        String outcome = result.outcome().name();
        lastResult = new ViewDtos.LastResult(ok, fail, skip, finishedAt, outcome);
        if (result.outcome() == RunOutcome.COMPLETED) {
            emit("done", Map.of("ok", ok, "fail", fail, "skip", skip, "finishedAt", finishedAt));
        } else {
            emit("aborted", Map.of("reason", outcome, "ok", ok, "fail", fail, "skip", skip));
        }
        log.info("[本轮结束] outcome={} 成功 {} / 失败 {} / 跳过 {}（处理 {}/{}）", outcome, ok, fail, skip,
                processed, total);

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
}
