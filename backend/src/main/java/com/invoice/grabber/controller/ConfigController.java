package com.invoice.grabber.controller;

import java.util.List;

import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.invoice.grabber.common.ApiResponse;
import com.invoice.grabber.dto.ViewDtos;
import com.invoice.grabber.entity.ConfigEntity;
import com.invoice.grabber.mapper.ConfigMapper;

/**
 * 配置读取（M1）。
 *
 * <p>M0 只实现读取，用于打通"库 → 接口 → 页面"。写入（含 DPAPI 加密、目录可写校验、
 * 换邮箱强制重填授权码）属 M1 范围，随 M1 一并落地。
 */
@RestController
@RequestMapping("/api/config")
public class ConfigController {

    private final ConfigMapper configMapper;
    private final ObjectMapper json;

    public ConfigController(ConfigMapper configMapper, ObjectMapper json) {
        this.configMapper = configMapper;
        this.json = json;
    }

    @GetMapping
    public ApiResponse<ViewDtos.ConfigView> get() {
        ConfigEntity e = configMapper.selectById(1);
        if (e == null) {
            return ApiResponse.ok(new ViewDtos.ConfigView("", false, List.of(), List.of(), null, null, ""));
        }
        return ApiResponse.ok(new ViewDtos.ConfigView(
                nvl(e.getMailAccount()),
                e.getAuthCode() != null && !e.getAuthCode().isBlank(),
                parseArray(e.getSenders()),
                parseArray(e.getKeywords()),
                e.getDateFrom(),
                e.getDateTo(),
                nvl(e.getSaveDir())));
    }

    private List<String> parseArray(String raw) {
        if (raw == null || raw.isBlank()) {
            return List.of();
        }
        try {
            return json.readValue(raw, new TypeReference<List<String>>() {
            });
        } catch (Exception ex) {
            // 库里的 JSON 损坏时按"不限"处理，避免整个配置页读不出来
            return List.of();
        }
    }

    private static String nvl(String value) {
        return value == null ? "" : value;
    }
}
