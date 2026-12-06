package com.jobpilot.claim.web;

import jakarta.validation.constraints.NotBlank;

/**
 * 提交用户自述（{@code POST /api/v1/claims}）。
 *
 * <p>{@code claimType} 取值为 {@code skill/experience/education/project/achievement/certification}
 * （与 {@code claims.claim_type} 的 ENUM 一致），未知值由服务层拒绝为 400。
 *
 * <p><b>不接收</b>：{@code userId}（身份来自令牌）、{@code claimId}/{@code claimFamilyId}
 * （由服务端生成，避免客户端指定业务 ID 造成冲突或越权）。
 */
public record SubmitClaimRequest(
        @NotBlank(message = "claimType 不能为空")
        String claimType,

        @NotBlank(message = "claimText 不能为空")
        String claimText) {
}
