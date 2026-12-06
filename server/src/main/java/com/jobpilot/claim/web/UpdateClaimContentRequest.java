package com.jobpilot.claim.web;

import jakarta.validation.constraints.NotBlank;

/**
 * 修改事实内容（{@code PUT /api/v1/claims/{claimId}/content}）。
 *
 * <p>语义是<b>追加新版本</b>，不是覆盖：旧版本与旧证据全部保留。
 */
public record UpdateClaimContentRequest(
        @NotBlank(message = "claimText 不能为空")
        String claimText) {
}
