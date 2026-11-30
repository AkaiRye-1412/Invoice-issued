package com.invoice.grabber.common;

import org.springframework.http.HttpStatus;

/**
 * 业务异常：携带对外错误码与 HTTP 状态（04 §2.1 / §2.3）。
 *
 * <p>约定：{@code 1001} 走 400、{@code 1002} 走 401、{@code 6001} 走 409，
 * 其余业务失败走 200 + 非 0 code（api-rules 第二节）。
 */
public class BizException extends RuntimeException {

    private final int code;
    private final HttpStatus status;

    public BizException(int code) {
        this(code, ErrorCode.messageOf(code), HttpStatus.OK);
    }

    public BizException(int code, String message) {
        this(code, message, HttpStatus.OK);
    }

    public BizException(int code, String message, HttpStatus status) {
        super(message);
        this.code = code;
        this.status = status;
    }

    public int getCode() {
        return code;
    }

    public HttpStatus getStatus() {
        return status;
    }
}
