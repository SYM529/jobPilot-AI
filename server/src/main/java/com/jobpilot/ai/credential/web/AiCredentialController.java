package com.jobpilot.ai.credential.web;

import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import com.jobpilot.ai.credential.AiCredentialService;
import com.jobpilot.ai.credential.CredentialTestResult;
import com.jobpilot.common.api.ApiErrorCode;
import com.jobpilot.common.api.ApiResponse;
import com.jobpilot.common.exception.BusinessException;
import com.jobpilot.common.web.RequestIdFilter;
import com.jobpilot.user.service.CurrentUserProvider;

import jakarta.servlet.http.HttpServletRequest;

/**
 * 个人模型密钥（BYOK）端点（E.24-A §5）。
 *
 * <p>身份只来自已验签的会话（{@link CurrentUserProvider}），
 * 请求体/查询串<b>不得</b>携带 userId——与项目其它端点的越权防护约定一致。
 *
 * <p>安全约束：
 * <ul>
 *   <li>任何响应都不包含明文密钥，只有掩码视图；</li>
 *   <li>请求 DTO 重写了 {@code toString()}，误打日志不会泄密；</li>
 *   <li>保存/测试的输入异常在这里映射为对应业务码。</li>
 * </ul>
 */
@RestController
@RequestMapping("/api/v1/me/ai-credential")
public class AiCredentialController {

    private final AiCredentialService service;

    private final CurrentUserProvider currentUserProvider;

    public AiCredentialController(
            AiCredentialService service, CurrentUserProvider currentUserProvider) {
        this.service = service;
        this.currentUserProvider = currentUserProvider;
    }

    @GetMapping
    public ResponseEntity<ApiResponse<AiCredentialService.CredentialView>> view(
            HttpServletRequest request) {
        long userId = currentUserProvider.requireCurrentUserId();
        try {
            return ResponseEntity.ok(ApiResponse.ok(service.view(userId),
                    RequestIdFilter.currentRequestId(request)));
        } catch (AiCredentialService.CredentialFeatureDisabledException ex) {
            throw new BusinessException(ApiErrorCode.NOT_IMPLEMENTED, ex.getMessage());
        }
    }

    @PutMapping
    public ResponseEntity<ApiResponse<AiCredentialService.CredentialView>> save(
            @RequestBody CredentialRequest body, HttpServletRequest request) {
        long userId = currentUserProvider.requireCurrentUserId();
        try {
            return ResponseEntity.ok(ApiResponse.ok(
                    service.save(userId, body.provider(), body.baseUrl(), body.model(), body.apiKey()),
                    RequestIdFilter.currentRequestId(request)));
        } catch (AiCredentialService.CredentialRejectedException ex) {
            throw new BusinessException(ApiErrorCode.INVALID_ARGUMENT, ex.getMessage());
        } catch (com.jobpilot.ai.credential.BaseUrlPolicy.BaseUrlRejectedException ex) {
            throw new BusinessException(ApiErrorCode.AI_CREDENTIAL_BASE_URL_REJECTED, ex.getMessage());
        } catch (AiCredentialService.CredentialFeatureDisabledException ex) {
            throw new BusinessException(ApiErrorCode.NOT_IMPLEMENTED, ex.getMessage());
        }
    }

    @DeleteMapping
    public ResponseEntity<ApiResponse<AiCredentialService.CredentialView>> delete(
            HttpServletRequest request) {
        long userId = currentUserProvider.requireCurrentUserId();
        try {
            return ResponseEntity.ok(ApiResponse.ok(service.delete(userId),
                    RequestIdFilter.currentRequestId(request)));
        } catch (AiCredentialService.CredentialFeatureDisabledException ex) {
            throw new BusinessException(ApiErrorCode.NOT_IMPLEMENTED, ex.getMessage());
        }
    }

    @PostMapping("/test")
    public ResponseEntity<ApiResponse<CredentialTestResult>> test(
            @RequestBody CredentialRequest body, HttpServletRequest request) {
        long userId = currentUserProvider.requireCurrentUserId();
        CredentialTestResult result;
        try {
            result = service.test(userId, body.provider(), body.baseUrl(), body.model(), body.apiKey());
        } catch (AiCredentialService.CredentialTestRateLimitedException ex) {
            throw new BusinessException(ApiErrorCode.AI_CREDENTIAL_TEST_RATE_LIMITED, ex.getMessage());
        } catch (com.jobpilot.ai.credential.BaseUrlPolicy.BaseUrlRejectedException ex) {
            throw new BusinessException(ApiErrorCode.AI_CREDENTIAL_BASE_URL_REJECTED, ex.getMessage());
        } catch (AiCredentialService.CredentialRejectedException ex) {
            throw new BusinessException(ApiErrorCode.INVALID_ARGUMENT, ex.getMessage());
        } catch (AiCredentialService.CredentialFeatureDisabledException ex) {
            throw new BusinessException(ApiErrorCode.NOT_IMPLEMENTED, ex.getMessage());
        }
        // 测试失败是"业务结论"而非"接口错误"：HTTP 200 + ok=false，
        // 由 data.message 给出类别化原因（不抛异常，避免把可预期结果做成 500）。
        return ResponseEntity.ok(ApiResponse.ok(result, RequestIdFilter.currentRequestId(request)));
    }

    /**
     * 保存/测试请求。
     *
     * <p>{@code apiKey} 可空：保存时表示沿用已存密钥，测试时表示用已存密钥。
     * {@code toString} 脱敏，确保误用日志不泄露密钥。
     */
    public record CredentialRequest(String provider, String baseUrl, String model, String apiKey) {

        @Override
        public String toString() {
            return "CredentialRequest{provider=" + provider + ", baseUrl=" + baseUrl
                    + ", model=" + model + ", apiKey=<withheld>}";
        }
    }
}
