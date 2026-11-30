package com.invoice.grabber.controller;

import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import com.invoice.grabber.common.ApiResponse;
import com.invoice.grabber.dto.ConfigSaveRequest;
import com.invoice.grabber.dto.ViewDtos;
import com.invoice.grabber.service.config.ConfigService;

import jakarta.validation.Valid;

/**
 * 配置接口（M1）：{@code GET} 回填表单、{@code PUT} 保存整套配置。
 *
 * <p>授权码出口只有布尔值；写入时的跨字段规则见 {@link ConfigService}。
 */
@RestController
@RequestMapping("/api/config")
public class ConfigController {

    private final ConfigService configService;

    public ConfigController(ConfigService configService) {
        this.configService = configService;
    }

    @GetMapping
    public ApiResponse<ViewDtos.ConfigView> get() {
        return ApiResponse.ok(configService.get());
    }

    @PutMapping
    public ApiResponse<ViewDtos.ConfigSaved> save(@Valid @RequestBody ConfigSaveRequest request) {
        return ApiResponse.ok("配置已保存", new ViewDtos.ConfigSaved(configService.save(request)));
    }
}
