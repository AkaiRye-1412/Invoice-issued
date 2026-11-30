package com.invoice.grabber.common;

/**
 * 统一响应结构（API-03）。
 *
 * @param code    0 表示成功，其余见 04 §2.3 错误码登记表
 * @param message 面向用户的提示
 * @param data    业务数据，可为 null
 */
public record ApiResponse<T>(int code, String message, T data) {

    public static <T> ApiResponse<T> ok(T data) {
        return new ApiResponse<>(0, "ok", data);
    }

    public static <T> ApiResponse<T> ok(String message, T data) {
        return new ApiResponse<>(0, message, data);
    }

    public static ApiResponse<Void> error(int code, String message) {
        return new ApiResponse<>(code, message, null);
    }
}
