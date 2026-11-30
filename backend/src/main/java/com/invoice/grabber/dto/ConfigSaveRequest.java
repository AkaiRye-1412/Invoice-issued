package com.invoice.grabber.dto;

import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

import java.util.List;

/**
 * {@code PUT /api/config} 请求体（04 §3.3）。
 *
 * <p>这里只放"单字段、Bean Validation 能判"的约束；跨字段规则（换邮箱必重填授权码、
 * 日期先后、白名单/关键词逐项格式）在 {@code ConfigValidator} 里用业务文案判定，
 * 因为它们的提示要带上具体值（如「发件人「xxx」格式不正确」）。
 *
 * @param authCode 空串 = 保持库中密文不变（评审 D4 例外见 ConfigValidator）
 */
public record ConfigSaveRequest(
        @NotBlank(message = "请填写邮箱地址")
        @Email(message = "邮箱地址格式不正确")
        @Size(max = 255, message = "邮箱地址长度不能超过 255")
        String mailAccount,

        @Size(max = 255, message = "授权码长度不能超过 255")
        String authCode,

        List<String> senders,

        List<String> keywords,

        Long dateFrom,

        Long dateTo,

        @NotBlank(message = "请选择保存目录")
        String saveDir) {
}
