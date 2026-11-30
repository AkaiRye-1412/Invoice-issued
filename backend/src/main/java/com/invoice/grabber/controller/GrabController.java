package com.invoice.grabber.controller;

import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import com.invoice.grabber.common.ApiResponse;
import com.invoice.grabber.dto.ViewDtos;
import com.invoice.grabber.service.orchestrator.GrabOrchestrator;

/** 抓取编排接口（M6）：状态、开始、停止、SSE 进度、本轮日志。 */
@RestController
@RequestMapping("/api/grab")
public class GrabController {

    private final GrabOrchestrator orchestrator;

    public GrabController(GrabOrchestrator orchestrator) {
        this.orchestrator = orchestrator;
    }

    @GetMapping("/status")
    public ApiResponse<ViewDtos.Status> status() {
        return ApiResponse.ok(orchestrator.status());
    }

    @PostMapping("/start")
    public ApiResponse<ViewDtos.TaskAccepted> start() {
        return ApiResponse.ok("抓取已开始", new ViewDtos.TaskAccepted(orchestrator.start()));
    }

    @PostMapping("/stop")
    public ApiResponse<ViewDtos.StopAccepted> stop() {
        orchestrator.stop();
        return ApiResponse.ok("已请求停止", new ViewDtos.StopAccepted(true));
    }

    /** SSE：令牌走 {@code ?token=}（EventSource 无法自定义请求头，04 §2.2）。 */
    @GetMapping(value = "/events", produces = MediaType.TEXT_EVENT_STREAM_VALUE)
    public SseEmitter events() {
        return orchestrator.subscribe();
    }

    @GetMapping("/log")
    public ApiResponse<ViewDtos.GrabLog> log() {
        return ApiResponse.ok(orchestrator.log());
    }
}
