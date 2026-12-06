package com.jobpilot.application.verify;

import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RestController;

import com.jobpilot.common.api.ApiResponse;
import com.jobpilot.common.web.RequestIdFilter;
import com.jobpilot.user.service.CurrentUserProvider;

import jakarta.servlet.http.HttpServletRequest;

/**
 * 材料核验只读端点（phase-d-claims-verifier §3）。
 *
 * <p>按需计算、返回三态报告，<b>不持久化</b>、不写状态、不触发审批。
 * userId 只来自 {@link CurrentUserProvider}；版本不存在、不属于该申请或跨用户时
 * 统一 40410（不泄露申请/版本存在性）。
 */
@RestController
public class VerificationController {

    private final MaterialVerifier verifier;

    private final CurrentUserProvider currentUserProvider;

    public VerificationController(
            MaterialVerifier verifier, CurrentUserProvider currentUserProvider) {
        this.verifier = verifier;
        this.currentUserProvider = currentUserProvider;
    }

    @GetMapping("/api/v1/applications/{applicationId}/versions/{versionId}/verification")
    public ApiResponse<VerificationReport> verification(
            @PathVariable("applicationId") long applicationId,
            @PathVariable("versionId") long versionId,
            HttpServletRequest httpRequest) {
        long userId = currentUserProvider.requireCurrentUserId();
        return ApiResponse.ok(
                verifier.verify(userId, applicationId, versionId),
                RequestIdFilter.currentRequestId(httpRequest));
    }
}
