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
 */
public class AiTaskFailureException extends RuntimeException {

    /** 未提供原因时的兜底错误码。 */
    public static final String DEFAULT_ERROR_CODE = "task_failed";

    private final String errorCode;

    public AiTaskFailureException(String errorCode) {
        super(normalize(errorCode));
        this.errorCode = normalize(errorCode);
    }

    public String errorCode() {
        return errorCode;
    }

    private static String normalize(String value) {
        if (value == null || value.isBlank()) {
            return DEFAULT_ERROR_CODE;
        }
        String trimmed = value.strip();
        return trimmed.length() <= 64 ? trimmed : trimmed.substring(0, 64);
    }
}
