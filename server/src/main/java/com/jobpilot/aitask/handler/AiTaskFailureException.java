package com.jobpilot.aitask.handler;

/**
 * 业务性任务失败（非基础设施异常）。
 *
 * <p><b>为什么需要</b>：worker 只看到异常对象；若业务失败直接抛
 * {@link IllegalStateException}，{@code ai_tasks.error_code} 会被写成异常类名
 * （如 {@code IllegalStateException}），真实原因（{@code not_configured /
 * ai_unavailable / ai_invalid_response}）就丢了——历史回放与前端提示只能显示
 * 无意义的类名。本异常把业务错误码显式带出，由 worker 原样落库。
 *
 * <p>错误码最长 64 字符（与 {@code ai_tasks.error_code} 列一致），超长截断。
 *
 * <p><b>是否可重试</b>：{@link #retryable()} 为 {@code false} 表示确定性失败
 * （配置缺失、输入非法等），重试不会成功——worker 会直接置终态，不消耗 0..3 重试预算。
 */
public class AiTaskFailureException extends RuntimeException {

    /** 未提供原因时的兜底错误码。 */
    public static final String DEFAULT_ERROR_CODE = "task_failed";

    private final String errorCode;

    private final boolean retryable;

    /** 默认按可重试处理（网络抖动、内部错误等）。 */
    public AiTaskFailureException(String errorCode) {
        this(errorCode, true);
    }

    public AiTaskFailureException(String errorCode, boolean retryable) {
        super(normalize(errorCode));
        this.errorCode = normalize(errorCode);
        this.retryable = retryable;
    }

    public String errorCode() {
        return errorCode;
    }

    /** 是否值得由 worker 重试；确定性失败应为 {@code false}。 */
    public boolean retryable() {
        return retryable;
    }

    private static String normalize(String value) {
        if (value == null || value.isBlank()) {
            return DEFAULT_ERROR_CODE;
        }
        String trimmed = value.strip();
        return trimmed.length() <= 64 ? trimmed : trimmed.substring(0, 64);
    }
}
