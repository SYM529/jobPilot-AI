package com.jobpilot.claim.web;

import java.util.List;

import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import com.jobpilot.claim.domain.Claim;
import com.jobpilot.claim.domain.ClaimType;
import com.jobpilot.claim.domain.ClaimVerificationStatus;
import com.jobpilot.claim.repository.ClaimRepository;
import com.jobpilot.claim.service.ClaimService;
import com.jobpilot.common.api.ApiErrorCode;
import com.jobpilot.common.api.ApiResponse;
import com.jobpilot.common.exception.BusinessException;
import com.jobpilot.common.web.RequestIdFilter;
import com.jobpilot.user.service.CurrentUserProvider;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;

/**
 * 事实层端点（E.4-D）。
 *
 * <ul>
 *   <li>{@code GET  /api/v1/claims?page&pageSize&status} → 分页列表；</li>
 *   <li>{@code GET  /api/v1/claims/{claimId}} → 详情（版本链 + 证据 + 身份状态）；</li>
 *   <li>{@code POST /api/v1/claims} → 提交用户自述（进入 needs_review，无证据）；</li>
 *   <li>{@code PUT  /api/v1/claims/{claimId}/content} → 修改（追加新版本，仍 needs_review）；</li>
 *   <li>{@code POST /api/v1/claims/{claimId}/confirmation} → 用户确认；</li>
 *   <li>{@code POST /api/v1/claims/{claimId}/rejection} → 用户拒绝。</li>
 * </ul>
 *
 * <p><b>安全</b>：全部端点受认证守卫保护（拦截器清单已登记）；userId 只来自
 * {@link CurrentUserProvider}；请求体没有 userId 通道；越权与不存在统一 404 40407。
 *
 * <p><b>为什么没有"AI 自动确认"端点</b>：AI 无权把事实置为 verified
 * （design：模型无权写 verified）。本控制器不提供任何绕过用户动作的路径。
 */
@RestController
@RequestMapping("/api/v1/claims")
public class ClaimController {

    private final ClaimService claimService;

    private final CurrentUserProvider currentUserProvider;

    public ClaimController(ClaimService claimService, CurrentUserProvider currentUserProvider) {
        this.claimService = claimService;
        this.currentUserProvider = currentUserProvider;
    }

    /**
     * 分页列表。
     *
     * <p>{@code resumeVersionId}（E.5-B）：可按"当前证据锚定的简历版本"过滤——
     * 简历详情页据此展示"该版本支撑了哪些事实"。非法值 400 40001。
     */
    @GetMapping
    public ApiResponse<ClaimDtos.Page> list(
            @RequestParam(name = "page", defaultValue = "1") int page,
            @RequestParam(name = "pageSize", defaultValue = "20") int pageSize,
            @RequestParam(name = "status", required = false) String status,
            @RequestParam(name = "resumeVersionId", required = false) Long resumeVersionId,
            HttpServletRequest httpRequest) {
        long userId = currentUserProvider.requireCurrentUserId();
        ClaimVerificationStatus filter = status == null || status.isBlank()
                ? null
                : ClaimVerificationStatus.fromDbValue(status);
        if (resumeVersionId != null && resumeVersionId <= 0) {
            throw new BusinessException(ApiErrorCode.INVALID_ARGUMENT, "resumeVersionId 必须为正整数");
        }
        ClaimRepository.Page result =
                claimService.list(userId, filter, page, pageSize, resumeVersionId);
        int size = Math.max(pageSize, 1);
        int totalPages = (int) ((result.total() + size - 1) / size);
        List<ClaimDtos.Item> items = result.items().stream()
                .map(claim -> ClaimDtos.Item.from(claim,
                        claimService.identityOf(userId, claim.claimFamilyId())))
                .toList();
        return ApiResponse.ok(
                new ClaimDtos.Page(items, Math.max(page, 1), size, result.total(), totalPages),
                RequestIdFilter.currentRequestId(httpRequest));
    }

    /**
     * 身份待定工作区（E.13 / E13-5，只读）。
     *
     * <p>返回"该用户当前处于 {@code pending_identity} 的族"各自的最新版本。
     * 这些事实<b>不参与</b>正常事实验证、职位匹配与材料生成，也不能在此确认
     * （后端 42204 兜底）。
     *
     * <p><b>刻意只读</b>：没有"解除待定/确认身份"的入口——身份判定与承载方式
     * 尚未有正式裁决与数据模型，本接口不制造第二套规则。
     *
     * <p>路径 {@code /pending-identity} 是字面量，优先于 {@code /{claimId}} 匹配。
     */
    @GetMapping("/pending-identity")
    public ApiResponse<List<ClaimDtos.Item>> pendingIdentity(HttpServletRequest httpRequest) {
        long userId = currentUserProvider.requireCurrentUserId();
        List<ClaimDtos.Item> items = claimService.pendingIdentityClaims(userId).stream()
                .map(claim -> ClaimDtos.Item.from(claim,
                        claimService.identityOf(userId, claim.claimFamilyId())))
                .toList();
        return ApiResponse.ok(items, RequestIdFilter.currentRequestId(httpRequest));
    }

    /** 详情。 */
    @GetMapping("/{claimId}")
    public ApiResponse<ClaimDtos.Detail> detail(
            @PathVariable("claimId") String claimId, HttpServletRequest httpRequest) {
        long userId = currentUserProvider.requireCurrentUserId();
        return ApiResponse.ok(
                ClaimDtos.Detail.from(claimService.detail(userId, claimId)),
                RequestIdFilter.currentRequestId(httpRequest));
    }

    /** 提交用户自述（进入待确认队列，不产生证据）。 */
    @PostMapping
    public ResponseEntity<ApiResponse<ClaimDtos.Detail>> submit(
            @Valid @RequestBody SubmitClaimRequest request, HttpServletRequest httpRequest) {
        long userId = currentUserProvider.requireCurrentUserId();
        ClaimType type = parseType(request.claimType());
        Claim created = claimService.submitStatement(
                userId, new ClaimService.SubmitStatement(type, request.claimText()));
        return ResponseEntity.status(HttpStatus.CREATED).body(
                ApiResponse.ok(
                        ClaimDtos.Detail.from(claimService.detail(userId, created.claimId())),
                        RequestIdFilter.currentRequestId(httpRequest)));
    }

    /** 修改内容 = 追加新版本。 */
    @PutMapping("/{claimId}/content")
    public ApiResponse<ClaimDtos.Detail> updateContent(
            @PathVariable("claimId") String claimId,
            @Valid @RequestBody UpdateClaimContentRequest request,
            HttpServletRequest httpRequest) {
        long userId = currentUserProvider.requireCurrentUserId();
        Claim updated = claimService.modify(userId, claimId, request.claimText());
        return ApiResponse.ok(
                ClaimDtos.Detail.from(claimService.detail(userId, updated.claimId())),
                RequestIdFilter.currentRequestId(httpRequest));
    }

    /** 用户确认。 */
    @PostMapping("/{claimId}/confirmation")
    public ApiResponse<ClaimDtos.Detail> confirm(
            @PathVariable("claimId") String claimId, HttpServletRequest httpRequest) {
        long userId = currentUserProvider.requireCurrentUserId();
        Claim confirmed = claimService.confirm(userId, claimId);
        return ApiResponse.ok(
                ClaimDtos.Detail.from(claimService.detail(userId, confirmed.claimId())),
                RequestIdFilter.currentRequestId(httpRequest));
    }

    /** 用户拒绝（永不创建证据）。 */
    @PostMapping("/{claimId}/rejection")
    public ApiResponse<ClaimDtos.Detail> reject(
            @PathVariable("claimId") String claimId, HttpServletRequest httpRequest) {
        long userId = currentUserProvider.requireCurrentUserId();
        Claim rejected = claimService.reject(userId, claimId);
        return ApiResponse.ok(
                ClaimDtos.Detail.from(claimService.detail(userId, rejected.claimId())),
                RequestIdFilter.currentRequestId(httpRequest));
    }

    private static ClaimType parseType(String raw) {
        try {
            return ClaimType.fromDbValue(raw);
        } catch (IllegalArgumentException ex) {
            throw new BusinessException(ApiErrorCode.INVALID_ARGUMENT, ex.getMessage());
        }
    }
}
