package com.jobpilot.claim.domain;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.math.BigDecimal;
import java.time.Instant;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * Claim 领域不变量（E.4-D）。
 *
 * <p>这些断言的意义是"错误的数据进不来"，而不是"代码能跑"：
 * 版本链、身份字段、状态流转都在构造阶段就被约束，服务层与数据库不必再兜底猜。
 */
class ClaimDomainTest {

    private static final Instant NOW = Instant.parse("2026-11-27T10:00:00Z");

    @Test
    @DisplayName("首版：version_no=1 且 supersedesId 必须为 null")
    void firstVersionHasNoSupersedes() {
        assertThat(claim(1, null, ClaimVerificationStatus.NEEDS_REVIEW).versionNo()).isEqualTo(1);
        assertThatThrownBy(() -> claim(1, 99L, ClaimVerificationStatus.NEEDS_REVIEW))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("首版");
    }

    @Test
    @DisplayName("非首版必须指向上一版（否则版本链断裂）")
    void laterVersionMustSupersede() {
        assertThat(claim(2, 7L, ClaimVerificationStatus.NEEDS_REVIEW).supersedesId()).isEqualTo(7L);
        assertThatThrownBy(() -> claim(2, null, ClaimVerificationStatus.NEEDS_REVIEW))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("非首版");
    }

    @Test
    @DisplayName("业务 ID 只允许 ASCII 且 ≤64（列是 VARCHAR(64) ascii_bin）")
    void businessIdsAreAsciiBounded() {
        assertThatThrownBy(() -> new Claim(1, 7, "cf_中文", "c_1_v1", 1, ClaimType.SKILL,
                "内容", hash(), ClaimSourceType.USER_PROVIDED,
                ClaimVerificationStatus.NEEDS_REVIEW, null, null, NOW, NOW, null))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("ASCII");
        assertThatThrownBy(() -> new Claim(1, 7, "cf_" + "a".repeat(70), "c_1_v1", 1,
                ClaimType.SKILL, "内容", hash(), ClaimSourceType.USER_PROVIDED,
                ClaimVerificationStatus.NEEDS_REVIEW, null, null, NOW, NOW, null))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("长度");
    }

    @Test
    @DisplayName("claim_text 不能空白；哈希必须是 64 位小写十六进制")
    void textAndHashAreStrict() {
        assertThatThrownBy(() -> new Claim(1, 7, "cf_1", "c_1_v1", 1, ClaimType.SKILL,
                "   ", hash(), ClaimSourceType.USER_PROVIDED,
                ClaimVerificationStatus.NEEDS_REVIEW, null, null, NOW, NOW, null))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("claim_text");
        assertThatThrownBy(() -> new Claim(1, 7, "cf_1", "c_1_v1", 1, ClaimType.SKILL,
                "内容", "ABC", ClaimSourceType.USER_PROVIDED,
                ClaimVerificationStatus.NEEDS_REVIEW, null, null, NOW, NOW, null))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("64 位");
    }

    @Test
    @DisplayName("confidence 仅表示提取置信度：[0,1]、三位小数、可空")
    void confidenceBounds() {
        assertThat(claimWithConfidence(new BigDecimal("0.850")).confidence())
                .isEqualByComparingTo("0.85");
        assertThatThrownBy(() -> claimWithConfidence(new BigDecimal("1.2")))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> claimWithConfidence(new BigDecimal("0.1234")))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("小数位");
    }

    @Test
    @DisplayName("状态流转只允许 needs_review → verified/rejected；其余抛异常")
    void transitionRules() {
        Claim pending = claim(1, null, ClaimVerificationStatus.NEEDS_REVIEW);
        assertThat(pending.transitionTo(ClaimVerificationStatus.VERIFIED, NOW).verificationStatus())
                .isEqualTo(ClaimVerificationStatus.VERIFIED);

        Claim rejected = claim(1, null, ClaimVerificationStatus.REJECTED);
        assertThatThrownBy(() -> rejected.transitionTo(ClaimVerificationStatus.VERIFIED, NOW))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("needs_review");

        assertThatThrownBy(() -> pending.transitionTo(ClaimVerificationStatus.NEEDS_REVIEW, NOW))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("相同");
    }

    @Test
    @DisplayName("软删除的 Claim 即使 verified 也不可消费")
    void deletedClaimIsNotVerified() {
        Claim deleted = new Claim(1, 7, "cf_1", "c_1_v1", 1, ClaimType.SKILL, "内容", hash(),
                ClaimSourceType.RESUME_PARSED, ClaimVerificationStatus.VERIFIED, null, null,
                NOW, NOW, NOW);
        assertThat(deleted.isVerified()).isFalse();
    }

    @Test
    @DisplayName("ClaimIds：family/claim 形态稳定，claim_id 由 family+版本推导")
    void idsAreDeterministic() {
        String family = ClaimIds.newFamilyId();
        assertThat(family).startsWith("cf_").hasSize(19);
        assertThat(ClaimIds.claimId(family, 2)).isEqualTo("c_" + family.substring(3) + "_v2");
        assertThat(ClaimIds.newEvidenceId()).startsWith("ev_");
        assertThat(ClaimIds.sha256Hex("abc")).hasSize(64).matches("[0-9a-f]{64}");
    }

    @Test
    @DisplayName("ClaimLocator：四要素校验（允许 page 为空，Q-25 待决；char 区间必须有效）")
    void locatorValidation() {
        assertThat(new ClaimLocator(null, 1, 0, 5).matchesLengthOf("abcde")).isTrue();
        assertThatThrownBy(() -> new ClaimLocator(0, 1, 0, 5))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("page");
        assertThatThrownBy(() -> new ClaimLocator(1, 1, 5, 5))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("charEnd");
        assertThatThrownBy(() -> new ClaimLocator(1, -1, 0, 5))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("paragraph");
    }

    @Test
    @DisplayName("ClaimLocator：paragraph 1-based（第一段 = 1），0 与负数拒绝（E.9-R1）")
    void locatorParagraphIsOneBased() {
        assertThat(new ClaimLocator(null, 1, 0, 5).paragraph()).isEqualTo(1);
        assertThat(new ClaimLocator(null, 2, 0, 5).paragraph()).isEqualTo(2);

        assertThatThrownBy(() -> new ClaimLocator(null, 0, 0, 5))
                .as("1-based：第 0 段不存在")
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("paragraph");
        assertThatThrownBy(() -> new ClaimLocator(null, -3, 0, 5))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("paragraph");
    }

    @Test
    @DisplayName("ClaimLocator：paragraph 可为 null，与 page 独立校验（E.9-R2）")
    void locatorParagraphMayBeNull() {
        assertThat(new ClaimLocator(null, null, 0, 5).paragraph()).isNull();
        assertThat(new ClaimLocator(9, null, 0, 5).paragraph()).isNull();
        assertThat(new ClaimLocator(9, 4, 0, 5).page()).isEqualTo(9);
        // page 的范围规则不套用到 paragraph，反之亦然
        assertThat(new ClaimLocator(1, 1, 0, 5).paragraph()).isEqualTo(1);
        assertThatThrownBy(() -> new ClaimLocator(null, 0, 0, 5))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("paragraph");
    }

    // ------------------------------------------------------------------

    private static Claim claim(int versionNo, Long supersedesId, ClaimVerificationStatus status) {
        return new Claim(1, 7, "cf_1", "c_1_v" + versionNo, versionNo, ClaimType.SKILL,
                "熟悉 Java", hash(), ClaimSourceType.USER_PROVIDED, status,
                null, supersedesId, NOW, NOW, null);
    }

    private static Claim claimWithConfidence(BigDecimal confidence) {
        return new Claim(1, 7, "cf_1", "c_1_v1", 1, ClaimType.SKILL, "熟悉 Java", hash(),
                ClaimSourceType.AI_EXTRACTED, ClaimVerificationStatus.NEEDS_REVIEW,
                confidence, null, NOW, NOW, null);
    }

    private static String hash() {
        return ClaimIds.sha256Hex("熟悉 Java");
    }
}
