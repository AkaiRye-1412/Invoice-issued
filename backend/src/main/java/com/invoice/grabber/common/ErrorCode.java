package com.invoice.grabber.common;

/**
 * 错误码登记（唯一真源为 04 §2.3，api-rules §4.1 与之逐条同步）。
 *
 * <p>纪律：{@code 2001} 预留不主动抛出；{@code 2002} 已作废不得复用；
 * {@code 3001}（账号凭据不对）与 {@code 3003}（密文解不开）不得混用。
 */
public final class ErrorCode {

    public static final int PARAM_INVALID = 1001;
    public static final int UNAUTHORIZED = 1002;
    public static final int CONFIG_INCOMPLETE = 2003;
    public static final int AUTH_INVALID = 3001;
    public static final int MAIL_UNREACHABLE = 3002;
    public static final int AUTH_UNDECRYPTABLE = 3003;
    public static final int SAVE_DIR_UNAVAILABLE = 5001;
    public static final int TASK_RUNNING = 6001;
    public static final int NO_TASK_TO_STOP = 6002;
    public static final int NO_LOG = 6003;
    public static final int SERVER_ERROR = 500000;

    private ErrorCode() {
    }

    public static String messageOf(int code) {
        return switch (code) {
            case PARAM_INVALID -> "参数校验失败";
            case UNAUTHORIZED -> "未授权访问";
            case CONFIG_INCOMPLETE -> "配置不完整，请先填写邮箱与授权码";
            case AUTH_INVALID -> "授权码无效或已失效，请重新生成并填写";
            case MAIL_UNREACHABLE -> "无法连接邮箱服务器，请检查网络后重试";
            case AUTH_UNDECRYPTABLE -> "授权码无法解密，请重新填写";
            case SAVE_DIR_UNAVAILABLE -> "保存目录不可用（不存在或无写入权限）";
            case TASK_RUNNING -> "已有抓取任务正在运行";
            case NO_TASK_TO_STOP -> "没有正在运行的任务可停止";
            case NO_LOG -> "抓取尚未开始，无日志可读";
            case SERVER_ERROR -> "操作失败，请稍后重试";
            default -> "未知错误";
        };
    }
}
