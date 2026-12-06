package com.jobpilot.common.exception;

import org.springframework.http.HttpStatus;

import com.jobpilot.common.api.ApiErrorCode;

/**
 * 业务异常（E.2-A1）。
 *
 * <p>与"未预期异常"的区别：
 * <ul>
 *   <li>本异常是**预期内**的失败（如资源不存在、状态不允许），消息可直接面向调用方；</li>
 *   <li>未预期异常一律由 {@code GlobalExceptionHandler} 兜底为通用 500，不向客户端暴露细节。</li>
 * </ul>
 *
 * <p><b>约束</b>：{@code message} 不得包含 SQL、表名、堆栈、密钥或内部类名。
 */
public class BusinessException extends RuntimeException {

    private static final long serialVersionUID = 1L;

    private final ApiErrorCode errorCode;

    private final HttpStatus httpStatus;

    public BusinessException(ApiErrorCode errorCode, String message) {
        this(errorCode, errorCode.httpStatus(), message, null);
    }

    public BusinessException(ApiErrorCode errorCode, String message, Throwable cause) {
        this(errorCode, errorCode.httpStatus(), message, cause);
    }

    public BusinessException(ApiErrorCode errorCode, HttpStatus httpStatus, String message) {
        this(errorCode, httpStatus, message, null);
    }

    public BusinessException(
            ApiErrorCode errorCode, HttpStatus httpStatus, String message, Throwable cause) {
        super(message, cause);
        this.errorCode = errorCode;
        this.httpStatus = httpStatus;
    }

    public ApiErrorCode errorCode() {
        return errorCode;
    }

    public HttpStatus httpStatus() {
        return httpStatus;
    }
}
