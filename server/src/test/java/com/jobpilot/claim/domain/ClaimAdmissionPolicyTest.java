package com.jobpilot.claim.domain;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Instant;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * 准入策略测试（E.4-D）：{@code pending_identity} 与"未验证"必须被挡住。
 *
 * <p>这里刻意覆盖"身份待定 + 已 verified"这个组合——它是最容易被绕过的场景：
 * 有人会说"但它已经确认过了"。规则是整族排除，**先看身份**，不看状态。
 */
class ClaimAdmissionPolicyTest {

    private static final Instant NOW = Instant.parse("2026-11-27T10:00:00Z");

    @Test
    @DisplayName("已确认 + 未删除 + 身份已确认 → 准入")
    void admitted() {
        ClaimAdmissionPolicy.Admission result =
                ClaimAdmissionPolicy.evaluate(claim(ClaimVerificationStatus.VERIFIED, null),
                        ClaimIdentityStatus.CONFIRMED);
        assertThat(result.admitted()).isTrue();
        assertThat(result.reasonCode()).isEqualTo("admitted");
    }

    @Test
    @DisplayName("身份待定：即使 verified 也整族排除（不允许用'已验证'绕过）")
    void pendingIdentityWinsEvenIfVerified() {
        ClaimAdmissionPolicy.Admission result =
                ClaimAdmissionPolicy.evaluate(claim(ClaimVerificationStatus.VERIFIED, null),
                        ClaimIdentityStatus.PENDING_IDENTITY);
        assertThat(result.admitted()).isFalse();
        assertThat(result.reasonCode()).isEqualTo("identity_pending");
    }

    @Test
    @DisplayName("未确认 / 已拒绝 / 已删除 → 各自的原因码")
    void otherRejections() {
        assertThat(ClaimAdmissionPolicy.evaluate(
                claim(ClaimVerificationStatus.NEEDS_REVIEW, null), ClaimIdentityStatus.CONFIRMED))
                .isEqualTo(new ClaimAdmissionPolicy.Admission(false, "not_verified"));
        assertThat(ClaimAdmissionPolicy.evaluate(
                claim(ClaimVerificationStatus.REJECTED, null), ClaimIdentityStatus.CONFIRMED))
                .isEqualTo(new ClaimAdmissionPolicy.Admission(false, "not_verified"));
        assertThat(ClaimAdmissionPolicy.evaluate(
                claim(ClaimVerificationStatus.VERIFIED, NOW), ClaimIdentityStatus.CONFIRMED))
                .isEqualTo(new ClaimAdmissionPolicy.Admission(false, "claim_deleted"));
    }

    @Test
    @DisplayName("身份状态为 null → 直接抛异常（未知不得当作已确认）")
    void nullIdentityIsRejected() {
        org.assertj.core.api.Assertions.assertThatThrownBy(() -> ClaimAdmissionPolicy.evaluate(
                claim(ClaimVerificationStatus.VERIFIED, null), null))
                .isInstanceOf(NullPointerException.class)
                .hasMessageContaining("identity");
    }

    private static Claim claim(ClaimVerificationStatus status, Instant deletedAt) {
        return new Claim(1, 7, "cf_1", "c_1_v1", 1, ClaimType.SKILL, "熟悉 Java",
                ClaimIds.sha256Hex("熟悉 Java"), ClaimSourceType.RESUME_PARSED, status,
                null, null, NOW, NOW, deletedAt);
    }
}
