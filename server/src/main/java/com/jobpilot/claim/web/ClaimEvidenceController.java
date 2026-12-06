package com.jobpilot.claim.web;

import java.util.List;

import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

import com.jobpilot.claim.service.ClaimBatchReviewService;
import com.jobpilot.claim.service.EvidenceLocationService;
import com.jobpilot.common.api.ApiErrorCode;
import com.jobpilot.common.api.ApiResponse;
import com.jobpilot.common.exception.BusinessException;
import com.jobpilot.common.web.RequestIdFilter;
import com.jobpilot.user.service.CurrentUserProvider;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;

/**
 * 证据定位与批量审核端点（E.5-E）。
 *
 * <ul>
 *   <li>{@code GET  /api/v1/claims/evidence/{evidenceId}/location}
 *       → 证据定位（简历摘录 → 版本/偏移/上下文；用户陈述 → Claim 追溯）；</li>
 *   <li>{@code POST /api/v1/claims/batch-review}
 *       → 批量确认/拒绝（逐条走 ClaimService，部分成功如实反馈）。</li>
 * </ul>
 *
 * <p><b>安全</b>：userId 只来自 {@link CurrentUserProvider}；
 * 跨用户证据/事实统一 404 40407；批量不绕过 ClaimService 状态机。
 */
@RestController
public class ClaimEvidenceController {

    private final EvidenceLocationService locationService;

    private final ClaimBatchReviewService batchReviewService;

    private final CurrentUserProvider currentUserProvider;

    public ClaimEvidenceController(
            EvidenceLocationService locationService,
            ClaimBatchReviewService batchReviewService,
            CurrentUserProvider currentUserProvider) {
        this.locationService = locationService;
        this.batchReviewService = batchReviewService;
        this.currentUserProvider = currentUserProvider;
    }

    /** 证据定位。 */
    @GetMapping("/api/v1/claims/evidence/{evidenceId}/location")
    public ApiResponse<LocationView> locate(
            @PathVariable("evidenceId") String evidenceId, HttpServletRequest httpRequest) {
        long userId = currentUserProvider.requireCurrentUserId();
        EvidenceLocationService.Location location = locationService.locate(userId, evidenceId);
        return ApiResponse.ok(LocationView.from(location),
                RequestIdFilter.currentRequestId(httpRequest));
    }

    /** 批量审核（确认/拒绝；逐条独立执行，部分成功如实反馈）。 */
    @PostMapping("/api/v1/claims/batch-review")
    public ApiResponse<BatchResultView> batchReview(
            @Valid @RequestBody BatchReviewRequest request, HttpServletRequest httpRequest) {
        long userId = currentUserProvider.requireCurrentUserId();
        ClaimBatchReviewService.Action action = parseAction(request.action());
        ClaimBatchReviewService.BatchResult result =
                batchReviewService.review(userId, action, request.claimIds());
        return ApiResponse.ok(BatchResultView.from(result),
                RequestIdFilter.currentRequestId(httpRequest));
    }

    private static ClaimBatchReviewService.Action parseAction(String raw) {
        try {
            return ClaimBatchReviewService.Action.valueOf(raw == null ? "" : raw.toUpperCase());
        } catch (IllegalArgumentException ex) {
            throw new BusinessException(ApiErrorCode.INVALID_ARGUMENT,
                    "action 只允许 confirm 或 reject");
        }
    }

    // ------------------------------------------------------------------
    // 请求/视图
    // ------------------------------------------------------------------

    /** 批量审核请求。 */
    public record BatchReviewRequest(String action, List<String> claimIds) {
    }

    /** 定位视图（直接映射服务层结果；不伪造缺失字段）。 */
    public record LocationView(
            String evidenceId,
            String evidenceType,
            String evidenceText,
            String claimId,
            String claimFamilyId,
            String verificationStatus,
            String statementSource,
            Long resumeVersionId,
            Long resumeId,
            String resumeTitle,
            Integer versionNo,
            LocatorView locator,
            boolean locatable,
            String failureReason,
            String contextText,
            int excerptStartInContext,
            int excerptEndInContext,
            Integer contentLength) {

        static LocationView from(EvidenceLocationService.Location location) {
            return new LocationView(
                    location.evidenceId(), location.evidenceType(), location.evidenceText(),
                    location.claimId(), location.claimFamilyId(), location.verificationStatus(),
                    location.statementSource(),
                    location.resumeVersionId(), location.resumeId(), location.resumeTitle(),
                    location.versionNo(),
                    location.locator() == null ? null : new LocatorView(
                            location.locator().page(), location.locator().paragraph(),
                            location.locator().charStart(), location.locator().charEnd()),
                    location.locatable(), location.failureReason(),
                    location.contextText(), location.excerptStartInContext(),
                    location.excerptEndInContext(), location.contentLength());
        }
    }

    /** 定位四要素视图（{@code paragraph} 1-based，可为 null；E.9-R1 / R2）。 */
    public record LocatorView(Integer page, Integer paragraph, int charStart, int charEnd) {
    }

    /** 批量结果视图。 */
    public record BatchResultView(
            String action,
            int requested,
            int succeeded,
            int failed,
            List<ItemView> results) {

        static BatchResultView from(ClaimBatchReviewService.BatchResult result) {
            return new BatchResultView(
                    result.action().name().toLowerCase(),
                    result.requested(), result.succeeded(), result.failed(),
                    result.results().stream()
                            .map(item -> new ItemView(
                                    item.claimId(), item.success(), item.errorCode(),
                                    item.message(), item.verificationStatus()))
                            .toList());
        }
    }

    /** 批量逐条结果视图。 */
    public record ItemView(
            String claimId,
            boolean success,
            Integer errorCode,
            String message,
            String verificationStatus) {
    }
}
