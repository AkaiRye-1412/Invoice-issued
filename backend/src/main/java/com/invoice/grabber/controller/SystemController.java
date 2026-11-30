package com.invoice.grabber.controller;

import java.util.Map;

import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import com.invoice.grabber.common.ApiResponse;

/** 系统接口：健康检查免令牌，供 Electron 启动探测（架构 2.2 / API-32）。 */
@RestController
@RequestMapping("/api/system")
public class SystemController {

    @GetMapping("/health")
    public ApiResponse<Map<String, String>> health() {
        // 只报后端契约版本，不带里程碑后缀：那个后缀每次迭代都会过时，反而误导排障
        return ApiResponse.ok(Map.of("status", "UP", "version", "0.1.0"));
    }
}
