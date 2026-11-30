package com.invoice.grabber.infra.mail;

import java.net.ConnectException;
import java.net.SocketTimeoutException;
import java.net.UnknownHostException;
import java.util.Locale;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import com.invoice.grabber.common.BizException;
import com.invoice.grabber.common.ErrorCode;

import jakarta.mail.AuthenticationFailedException;
import jakarta.mail.MessagingException;

/**
 * Jakarta Mail 异常 → 业务错误码的唯一归口（04 §2.3）。
 *
 * <p>纪律（评审 E3）：{@code 3001} 只表示"账号/授权码不对"，{@code 3002} 表示"连不上"，
 * {@code 3003} 表示"本机解不开密文"。三者混用会让用户按错误方向排查。
 *
 * <p>对外文案固定使用 06 §五 的原文，技术细节只进日志，不糊到界面上。
 */
public final class MailErrors {

    private static final Logger sys = LoggerFactory.getLogger(MailErrors.class);

    private MailErrors() {
    }

    /** 登录被拒：授权码错误、被吊销、或未开启 IMAP 服务。 */
    public static BizException authInvalid() {
        return new BizException(ErrorCode.AUTH_INVALID, ErrorCode.messageOf(ErrorCode.AUTH_INVALID));
    }

    /** 连不上：断网、DNS 失败、端口被拦、连接或登录超时。 */
    public static BizException unreachable(Throwable cause) {
        sys.warn("IMAP 连接失败：{}", describe(cause));
        return new BizException(ErrorCode.MAIL_UNREACHABLE, ErrorCode.messageOf(ErrorCode.MAIL_UNREACHABLE));
    }

    /** 密文解不开：换机器 / 换 Windows 用户 / 库被拷走。 */
    public static BizException undecryptable(Throwable cause) {
        sys.warn("授权码无法解密：{}", describe(cause));
        return new BizException(ErrorCode.AUTH_UNDECRYPTABLE, ErrorCode.messageOf(ErrorCode.AUTH_UNDECRYPTABLE));
    }

    /**
     * 把连接中抛出的异常翻译成业务异常。
     *
     * @param duringLogin {@code true} 仅用于区分日志措辞：登录阶段的失败才可能是 {@code 3001}
     */
    public static BizException translate(MessagingException e, boolean duringLogin) {
        if (duringLogin && isAuthFailure(e)) {
            return authInvalid();
        }
        return unreachable(e);
    }

    /**
     * 判断是否真的"凭据不对"。
     *
     * <p>Jakarta Mail 在部分服务器上把 {@code AUTHENTICATIONFAILED} 包在普通
     * {@link MessagingException} 里（{@code nextException} 或 {@code cause}），
     * 所以既要看类型，也要沿着异常链看每一层的文本。
     */
    static boolean isAuthFailure(MessagingException e) {
        Throwable cursor = e;
        int guard = 0;
        while (cursor != null && guard++ < 10) {
            if (cursor instanceof AuthenticationFailedException) {
                return true;
            }
            String message = cursor.getMessage() == null ? "" : cursor.getMessage().toLowerCase(Locale.ROOT);
            // QQ 的登录失败响应形如 "Login fail. Please enter your authorization code..."
            if (message.contains("login fail") || message.contains("authenticationfailed")
                    || message.contains("authentication failed")) {
                return true;
            }
            if (cursor instanceof MessagingException me && me.getNextException() != null
                    && me.getNextException() != cursor) {
                cursor = me.getNextException();
                continue;
            }
            cursor = cursor.getCause();
        }
        return false;
    }

    static String describe(Throwable e) {
        if (e == null) {
            return "未知原因";
        }
        StringBuilder sb = new StringBuilder(e.getClass().getSimpleName());
        if (e.getMessage() != null && !e.getMessage().isBlank()) {
            sb.append(": ").append(e.getMessage());
        }
        Throwable cursor = e;
        int depth = 0;
        while (cursor != null && depth < 5) {
            if (cursor instanceof SocketTimeoutException) {
                sb.append("（socket 超时）");
                break;
            }
            if (cursor instanceof ConnectException) {
                sb.append("（连接被拒绝/不可达）");
                break;
            }
            if (cursor instanceof UnknownHostException) {
                sb.append("（DNS 解析失败）");
                break;
            }
            cursor = cursor.getCause();
            depth++;
        }
        return sb.toString();
    }
}
