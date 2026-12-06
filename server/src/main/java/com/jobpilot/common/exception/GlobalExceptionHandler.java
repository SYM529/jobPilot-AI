package com.jobpilot.common.exception;

import java.util.List;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.validation.FieldError;
import org.springframework.web.HttpMediaTypeNotSupportedException;
import org.springframework.web.HttpRequestMethodNotSupportedException;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.MissingServletRequestParameterException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;
import org.springframework.web.servlet.NoHandlerFoundException;
import org.springframework.web.servlet.resource.NoResourceFoundException;

import com.jobpilot.auth.identity.UnauthenticatedException;
import com.jobpilot.common.api.ApiErrorCode;
import com.jobpilot.common.api.ApiResponse;
import com.jobpilot.common.api.FieldErrorPayload;
import com.jobpilot.common.api.FieldViolation;
import com.jobpilot.common.web.RequestIdFilter;
import com.jobpilot.user.service.IdentityUnavailableException;
import com.jobpilot.user.service.UserProfileService;

import jakarta.servlet.http.HttpServletRequest;

/**
 * 全局异常处理（E.2-A1）。
 *
 * <p>把所有异常收敛为统一的 {@link ApiResponse} 结构，并保证：
 * <ul>
 *   <li>HTTP 状态码语义正确（4xx 表示调用方问题，5xx 表示服务端问题）；</li>
 *   <li>业务码与 HTTP 状态码**分开**表达，互不替代；</li>
 *   <li>对外消息不含堆栈、SQL、密钥、类名；</li>
 *   <li>未预期异常只在服务端日志记录完整堆栈，并带上同一请求 ID。</li>
 * </ul>
 */
@RestControllerAdvice
public class GlobalExceptionHandler {

    private static final Logger log = LoggerFactory.getLogger(GlobalExceptionHandler.class);

    /** 业务异常：使用异常自身携带的业务码与 HTTP 状态。 */
    @ExceptionHandler(BusinessException.class)
    public ResponseEntity<ApiResponse<Void>> handleBusiness(
            BusinessException ex, HttpServletRequest request) {
        String requestId = RequestIdFilter.currentRequestId(request);
        log.info(
                "requestId={} business error path={} code={} message={}",
                requestId,
                request.getRequestURI(),
                ex.errorCode().code(),
                ex.getMessage());
        return ResponseEntity.status(ex.httpStatus())
                .body(ApiResponse.error(ex.errorCode(), ex.getMessage(), requestId));
    }

    /**
     * 未认证：401 + {@code 40101}。
     *
     * <p><b>不向客户端解释原因</b>：令牌缺失、签名错、过期对调用方是同一件事——重新认证。
     * 区分它们只会给攻击者反馈。服务端日志也只记路径，不记令牌内容。
     */
    @ExceptionHandler(UnauthenticatedException.class)
    public ResponseEntity<ApiResponse<Void>> handleUnauthenticated(
            UnauthenticatedException ex, HttpServletRequest request) {
        String requestId = RequestIdFilter.currentRequestId(request);
        log.info("requestId={} unauthenticated path={}", requestId, request.getRequestURI());
        return ResponseEntity.status(ApiErrorCode.UNAUTHENTICATED.httpStatus())
                .body(ApiResponse.error(ApiErrorCode.UNAUTHENTICATED, null, requestId));
    }

    /**
     * 认证能力未装配 / 依赖不可用：503 + {@code 50301}。
     *
     * <p><b>为什么不复用 401</b>：这是服务端配置缺失，不是调用方凭证有问题。
     * 返回 401 会让客户端反复重登，而登录接口同样不可用——用户永远出不来。
     */
    @ExceptionHandler(IdentityUnavailableException.class)
    public ResponseEntity<ApiResponse<Void>> handleIdentityUnavailable(
            IdentityUnavailableException ex, HttpServletRequest request) {
        String requestId = RequestIdFilter.currentRequestId(request);
        log.warn(
                "requestId={} identity unavailable path={} reason={}",
                requestId,
                request.getRequestURI(),
                ex.getMessage());
        return ResponseEntity.status(ApiErrorCode.DEPENDENCY_UNAVAILABLE.httpStatus())
                .body(ApiResponse.error(ApiErrorCode.DEPENDENCY_UNAVAILABLE, null, requestId));
    }

    /**
     * 当前用户尚无个人档案：404 + {@code 40402}（E.2-D1 U-5 正式裁决）。
     *
     * <p><b>为什么不是 401</b>：身份有效（守卫已通过），只是该用户还没建档——
     * 客户端据此进入"首次建档"流程（PUT 即创建）。
     * <b>为什么不是 40401</b>：40401 表示路由不存在；40402 表示路由正确、
     * 资源明确缺失，语义分层让客户端可以程序化区分。
     */
    @ExceptionHandler(UserProfileService.ProfileNotFoundException.class)
    public ResponseEntity<ApiResponse<Void>> handleProfileNotFound(
            UserProfileService.ProfileNotFoundException ex, HttpServletRequest request) {
        String requestId = RequestIdFilter.currentRequestId(request);
        log.info("requestId={} profile not found path={}", requestId, request.getRequestURI());
        return ResponseEntity.status(ApiErrorCode.PROFILE_NOT_FOUND.httpStatus())
                .body(ApiResponse.error(ApiErrorCode.PROFILE_NOT_FOUND, null, requestId));
    }

    /** 请求体校验失败（Bean Validation）：返回字段级明细，不回显被拒绝的原始值。 */
    @ExceptionHandler(MethodArgumentNotValidException.class)
    public ResponseEntity<ApiResponse<FieldErrorPayload>> handleValidation(
            MethodArgumentNotValidException ex, HttpServletRequest request) {
        String requestId = RequestIdFilter.currentRequestId(request);
        List<FieldViolation> violations = ex.getBindingResult().getFieldErrors().stream()
                .map(this::toViolation)
                .toList();
        log.info(
                "requestId={} validation failed path={} violations={}",
                requestId,
                request.getRequestURI(),
                violations.size());
        return ResponseEntity.status(ApiErrorCode.INVALID_ARGUMENT.httpStatus())
                .body(ApiResponse.validationError(
                        ApiErrorCode.INVALID_ARGUMENT, null, violations, requestId));
    }

    /** 请求体无法解析：仅告知格式错误，不暴露底层 Jackson 消息（可能含字段路径与类名）。 */
    @ExceptionHandler(HttpMessageNotReadableException.class)
    public ResponseEntity<ApiResponse<Void>> handleUnreadableBody(
            HttpMessageNotReadableException ex, HttpServletRequest request) {
        String requestId = RequestIdFilter.currentRequestId(request);
        log.info(
                "requestId={} unreadable body path={} cause={}",
                requestId,
                request.getRequestURI(),
                ex.getClass().getSimpleName());
        return ResponseEntity.status(ApiErrorCode.MALFORMED_BODY.httpStatus())
                .body(ApiResponse.error(ApiErrorCode.MALFORMED_BODY, null, requestId));
    }

    /** 参数类型不匹配：只回显参数名，不回显原始值或类型细节。 */
    @ExceptionHandler(MethodArgumentTypeMismatchException.class)
    public ResponseEntity<ApiResponse<Void>> handleTypeMismatch(
            MethodArgumentTypeMismatchException ex, HttpServletRequest request) {
        String requestId = RequestIdFilter.currentRequestId(request);
        log.info(
                "requestId={} type mismatch path={} parameter={}",
                requestId,
                request.getRequestURI(),
                ex.getName());
        return ResponseEntity.status(ApiErrorCode.TYPE_MISMATCH.httpStatus())
                .body(ApiResponse.error(
                        ApiErrorCode.TYPE_MISMATCH,
                        "参数类型错误：" + ex.getName(),
                        requestId));
    }

    /** 缺少必填请求参数。 */
    @ExceptionHandler(MissingServletRequestParameterException.class)
    public ResponseEntity<ApiResponse<Void>> handleMissingParameter(
            MissingServletRequestParameterException ex, HttpServletRequest request) {
        String requestId = RequestIdFilter.currentRequestId(request);
        log.info(
                "requestId={} missing parameter path={} parameter={}",
                requestId,
                request.getRequestURI(),
                ex.getParameterName());
        return ResponseEntity.status(ApiErrorCode.MISSING_PARAMETER.httpStatus())
                .body(ApiResponse.error(
                        ApiErrorCode.MISSING_PARAMETER,
                        "缺少必要参数：" + ex.getParameterName(),
                        requestId));
    }

    /** HTTP 方法不支持。 */
    @ExceptionHandler(HttpRequestMethodNotSupportedException.class)
    public ResponseEntity<ApiResponse<Void>> handleMethodNotSupported(
            HttpRequestMethodNotSupportedException ex, HttpServletRequest request) {
        String requestId = RequestIdFilter.currentRequestId(request);
        log.info(
                "requestId={} method not allowed path={} method={}",
                requestId,
                request.getRequestURI(),
                ex.getMethod());
        return ResponseEntity.status(ApiErrorCode.METHOD_NOT_ALLOWED.httpStatus())
                .body(ApiResponse.error(ApiErrorCode.METHOD_NOT_ALLOWED, null, requestId));
    }

    /** Content-Type 不支持。 */
    @ExceptionHandler(HttpMediaTypeNotSupportedException.class)
    public ResponseEntity<ApiResponse<Void>> handleUnsupportedMediaType(
            HttpMediaTypeNotSupportedException ex, HttpServletRequest request) {
        String requestId = RequestIdFilter.currentRequestId(request);
        log.info(
                "requestId={} unsupported media type path={} contentType={}",
                requestId,
                request.getRequestURI(),
                ex.getContentType());
        return ResponseEntity.status(ApiErrorCode.UNSUPPORTED_MEDIA_TYPE.httpStatus())
                .body(ApiResponse.error(ApiErrorCode.UNSUPPORTED_MEDIA_TYPE, null, requestId));
    }

    /**
     * 上传文件超过容器上限（E.3-A）：映射为 400 {@code 40001}，<b>不是 500</b>。
     *
     * <p>api-convention 未定义 413 区间，因此按"参数问题"处理；
     * 消息只说明上限语义，不回显文件内容。
     */
    @ExceptionHandler({
            org.springframework.web.multipart.MaxUploadSizeExceededException.class,
            org.springframework.web.multipart.support.MissingServletRequestPartException.class})
    public ResponseEntity<ApiResponse<Void>> handleMultipartProblem(
            Exception ex, HttpServletRequest request) {
        String requestId = RequestIdFilter.currentRequestId(request);
        log.info("requestId={} multipart rejected path={} type={}",
                requestId, request.getRequestURI(), ex.getClass().getSimpleName());
        String message = ex instanceof org.springframework.web.multipart.MaxUploadSizeExceededException
                ? "文件超过大小限制"
                : "缺少上传文件字段 file";
        return ResponseEntity.status(ApiErrorCode.INVALID_ARGUMENT.httpStatus())
                .body(ApiResponse.error(ApiErrorCode.INVALID_ARGUMENT, message, requestId));
    }

    /** 静态资源/路由未命中（Spring 6.1+ 对未映射路径抛出的异常）。 */
    @ExceptionHandler(NoResourceFoundException.class)
    public ResponseEntity<ApiResponse<Void>> handleNoResource(
            NoResourceFoundException ex, HttpServletRequest request) {
        return notFound(request);
    }

    /** 未找到处理器（需显式开启 throw-exception-if-no-handler-found 时才可能出现）。 */
    @ExceptionHandler(NoHandlerFoundException.class)
    public ResponseEntity<ApiResponse<Void>> handleNoHandler(
            NoHandlerFoundException ex, HttpServletRequest request) {
        return notFound(request);
    }

    /**
     * 兜底：未预期异常。
     *
     * <p>服务端记录完整堆栈（含请求 ID），客户端只得到通用消息 —— 避免泄露内部实现。
     */
    @ExceptionHandler(Exception.class)
    public ResponseEntity<ApiResponse<Void>> handleUnexpected(
            Exception ex, HttpServletRequest request) {
        String requestId = RequestIdFilter.currentRequestId(request);
        log.error(
                "requestId={} unhandled exception path={} method={}",
                requestId,
                request.getRequestURI(),
                request.getMethod(),
                ex);
        return ResponseEntity.status(HttpStatus.INTERNAL_SERVER_ERROR)
                .body(ApiResponse.error(ApiErrorCode.INTERNAL_ERROR, null, requestId));
    }

    private ResponseEntity<ApiResponse<Void>> notFound(HttpServletRequest request) {
        String requestId = RequestIdFilter.currentRequestId(request);
        log.info("requestId={} route not found path={}", requestId, request.getRequestURI());
        return ResponseEntity.status(ApiErrorCode.NOT_FOUND.httpStatus())
                .body(ApiResponse.error(ApiErrorCode.NOT_FOUND, null, requestId));
    }

    private FieldViolation toViolation(FieldError error) {
        String reason = error.getDefaultMessage();
        return new FieldViolation(error.getField(), (reason == null || reason.isBlank())
                ? "取值不合法"
                : reason);
    }
}
