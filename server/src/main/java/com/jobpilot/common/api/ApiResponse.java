package com.jobpilot.common.api;

import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;

import com.jobpilot.common.constant.ApiConstants;

/**
 * 统一 API 响应结构（E.2-A1）。
 *
 * <p>成功与失败**使用同一结构**，仅 {@code code} 与 HTTP 状态不同，便于前端统一处理。
 *
 * <p><b>字段语义</b>：
 * <ul>
 *   <li>{@code code} —— 业务码（{@link ApiErrorCode#code()}），成功为 {@code 0}；<b>不是</b> HTTP 状态码；</li>
 *   <li>{@code message} —— 面向调用方的简短说明，不含堆栈/SQL/内部类名；</li>
 *   <li>{@code data} —— 业务数据；<b>失败时为 {@code null}</b>，唯一例外是参数校验失败（HTTP 400）
 *       时为 {@link FieldErrorPayload}（形如 {@code {"errors":[{"field":"...","reason":"..."}]}}）；</li>
 *   <li>{@code timestamp} —— UTC ISO-8601 字符串（以 {@code Z} 结尾，单位毫秒），不受宿主时区影响；</li>
 *   <li>{@code requestId} —— 本次请求最终生效的请求 ID，与响应头 {@code X-Request-Id} 一致。</li>
 * </ul>
 *
 * <p><b>安全约束</b>：{@code message} 与 {@code data} 均不得承载内部异常信息。
 */
public record ApiResponse<T>(
        int code,
        String message,
        T data,
        String timestamp,
        String requestId) {

    /**
     * 成功响应（带数据）。
     *
     * @param data      业务数据，可为 {@code null}
     * @param requestId 本次请求 ID
     */
    public static <T> ApiResponse<T> ok(T data, String requestId) {
        return new ApiResponse<>(
                ApiErrorCode.SUCCESS.code(),
                ApiErrorCode.SUCCESS.defaultMessage(),
                data,
                utcNow(),
                requestId);
    }

    /**
     * 成功响应（无数据）。
     */
    public static ApiResponse<Void> ok(String requestId) {
        return ok(null, requestId);
    }

    /**
     * 失败响应（无字段明细）。
     */
    public static ApiResponse<Void> error(ApiErrorCode errorCode, String message, String requestId) {
        return new ApiResponse<>(
                errorCode.code(),
                resolveMessage(errorCode, message),
                null,
                utcNow(),
                requestId);
    }

    /**
     * 失败响应：<b>参数校验失败专用</b>，携带字段级明细。
     *
     * <p><b>为什么单独一个工厂方法、而不是让调用方传任意 {@code details}</b>：
     * {@code api-convention.md} §2.4 规定失败响应<b>只能</b>在参数校验失败时携带 {@code data}，
     * 且形状必须固定为 {@code {"errors":[...]}}。若保留一个泛型 {@code details} 参数，
     * 任何人都能把业务数据塞进失败响应——规范就形同虚设。此处收窄类型即是执行规范。
     *
     * @param violations 字段级明细；不得包含异常堆栈、SQL 或数据库列名
     */
    public static ApiResponse<FieldErrorPayload> validationError(
            ApiErrorCode errorCode,
            String message,
            List<FieldViolation> violations,
            String requestId) {
        return new ApiResponse<>(
                errorCode.code(),
                resolveMessage(errorCode, message),
                new FieldErrorPayload(violations),
                utcNow(),
                requestId);
    }

    /** UTC 当前时刻的 ISO-8601 表示：截断到毫秒，保证以 {@code Z} 结尾。 */
    private static String utcNow() {
        return Instant.now().truncatedTo(ChronoUnit.MILLIS).toString();
    }

    /** 未显式提供消息时回落到错误码默认文案。 */
    private static String resolveMessage(ApiErrorCode errorCode, String message) {
        if (message == null || message.isBlank()) {
            return errorCode.defaultMessage();
        }
        return message;
    }

    /** 请求 ID 缺失时的兜底展示值（正常流程不会出现）。 */
    public static String unknownRequestId() {
        return "unknown";
    }

    /** 便于日志中标注服务名，避免各处重复字面量。 */
    public static String serviceName() {
        return ApiConstants.SERVICE_NAME;
    }
}
