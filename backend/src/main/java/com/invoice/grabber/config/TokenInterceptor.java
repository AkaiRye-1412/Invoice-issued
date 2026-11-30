package com.invoice.grabber.config;

import java.io.IOException;
import java.nio.charset.StandardCharsets;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.web.servlet.HandlerInterceptor;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.invoice.grabber.common.ApiResponse;
import com.invoice.grabber.common.ErrorCode;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

/**
 * 启动令牌校验（API-02 / API-31）。
 *
 * <ul>
 *   <li>普通接口：请求头 {@code X-App-Token}</li>
 *   <li>SSE 接口：{@code EventSource} 无法自定义请求头，改走 query 参数 {@code ?token=}（04 §2.2）</li>
 *   <li>{@code /api/system/health} 免校验，供 Electron 轮询（API-32）</li>
 * </ul>
 */
@Component
public class TokenInterceptor implements HandlerInterceptor {

    private static final Logger accessLog = LoggerFactory.getLogger("app.access");
    private static final Logger log = LoggerFactory.getLogger(TokenInterceptor.class);

    private final AppProperties props;
    private final ObjectMapper objectMapper;

    public TokenInterceptor(AppProperties props, ObjectMapper objectMapper) {
        this.props = props;
        this.objectMapper = objectMapper;
    }

    @Override
    public boolean preHandle(HttpServletRequest request, HttpServletResponse response, Object handler)
            throws IOException {
        long started = System.currentTimeMillis();
        String path = request.getRequestURI();
        // 预检请求不带自定义头，不能按"缺令牌"拒绝，否则 CORS 预检永远失败
        if ("OPTIONS".equalsIgnoreCase(request.getMethod())) {
            return true;
        }
        String provided = request.getHeader("X-App-Token");
        if (provided == null || provided.isBlank()) {
            provided = request.getParameter("token");
        }
        boolean passed = provided != null && provided.equals(props.getToken());
        // 访问日志只记校验结果，不记令牌值，也不记带 ?token= 的完整 URL（API-05 / 04 §2.4）
        accessLog.info("{} {} token={} cost={}ms", request.getMethod(), path, passed ? "pass" : "fail",
                System.currentTimeMillis() - started);

        if (passed) {
            return true;
        }
        if (props.getToken() == null || props.getToken().isBlank()) {
            log.error("未配置启动令牌（app.token 为空），拒绝所有业务请求");
        }
        response.setStatus(HttpServletResponse.SC_UNAUTHORIZED);
        response.setCharacterEncoding(StandardCharsets.UTF_8.name());
        response.setContentType(MediaType.APPLICATION_JSON_VALUE);
        response.getWriter().write(objectMapper.writeValueAsString(
                ApiResponse.error(ErrorCode.UNAUTHORIZED, "与程序的连接已失效，请重启程序")));
        return false;
    }
}
