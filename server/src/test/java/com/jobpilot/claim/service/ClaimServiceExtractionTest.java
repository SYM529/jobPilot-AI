package com.jobpilot.claim.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import com.jobpilot.claim.audit.InMemoryClaimAuditLog;
import com.jobpilot.claim.domain.Claim;
import com.jobpilot.claim.domain.ClaimEvidence;
import com.jobpilot.claim.domain.ClaimLocator;
import com.jobpilot.claim.domain.ClaimSourceType;
import com.jobpilot.claim.domain.ClaimType;
import com.jobpilot.claim.domain.ClaimVerificationStatus;
import com.jobpilot.claim.domain.EvidenceType;
import com.jobpilot.claim.repository.InMemoryClaimEvidenceRepository;
import com.jobpilot.claim.repository.InMemoryClaimRepository;
import com.jobpilot.common.api.ApiErrorCode;
import com.jobpilot.common.exception.BusinessException;

/**
 * AI 抽取候选入库测试（E.5-C）。
 *
 * <p>四条线：AI 只能创建 needs_review（绝无 verified 通道）；证据随抽取同事务写入；
 * 重复抽取不重复建族；pending_identity 整族排除与 D-1 同族最新版本规则不因本入口改变。
 */
class ClaimServiceExtractionTest {

    private static final long USER = 7L;

    private static final long OTHER = 8L;

    private static final Instant NOW = Instant.parse("2026-11-27T12:00:00Z");

    private static final long RESUME_VERSION = 101L;

    private static final String EVIDENCE_TEXT = "熟悉 Java 与 Spring Boot";

    private static final ClaimLocator LOCATOR = new ClaimLocator(null, 1, 5, 5 + EVIDENCE_TEXT.length());

    private InMemoryClaimRepository claims;

    private InMemoryClaimEvidenceRepository evidence;

    private ClaimService service;

    @BeforeEach
    void setUp() {
        claims = new InMemoryClaimRepository();
        claims.setFixedCreatedAt(NOW);
        evidence = new InMemoryClaimEvidenceRepository();
        evidence.setFixedCreatedAt(NOW);
        service = new ClaimService(claims, evidence, new InMemoryClaimAuditLog(),
                new ConfiguredClaimFamilyIdentityRegistry(List.of()),
                Clock.fixed(NOW, ZoneOffset.UTC));
    }

    private ClaimService.ExtractedCandidate candidate(String text) {
        return new ClaimService.ExtractedCandidate(
                ClaimType.SKILL, text, null, RESUME_VERSION, text, LOCATOR);
    }

    @Test
    @DisplayName("AI 候选入库：AI_EXTRACTED + needs_review + 摘录证据（含 resumeVersionId 与 locator）")
    void extractedCandidateEntersNeedsReviewWithEvidence() {
        List<ClaimService.CreatedFact> created =
                service.submitExtractedCandidates(USER, List.of(candidate(EVIDENCE_TEXT)));

        assertThat(created).hasSize(1);
        Claim claim = claims.findByClaimIdAndUserId(created.get(0).claimId(), USER).orElseThrow();
        assertThat(claim.verificationStatus()).isEqualTo(ClaimVerificationStatus.NEEDS_REVIEW);
        assertThat(claim.sourceType()).isEqualTo(ClaimSourceType.AI_EXTRACTED);
        assertThat(claim.versionNo()).isEqualTo(1);
        assertThat(claim.confidence()).isNull();

        List<ClaimEvidence> rows = evidence.findByClaim(USER, claim.claimId());
        assertThat(rows).hasSize(1);
        assertThat(rows.get(0).evidenceType()).isEqualTo(EvidenceType.RESUME_EXCERPT);
        assertThat(rows.get(0).resumeVersionId()).isEqualTo(RESUME_VERSION);
        assertThat(rows.get(0).locator()).isEqualTo(LOCATOR);
        assertThat(rows.get(0).evidenceText()).isEqualTo(EVIDENCE_TEXT);
    }

    @Test
    @DisplayName("AI 不能把候选置为 verified：未确认候选不进入匹配准入")
    void unconfirmedCandidateNeverAdmitted() {
        service.submitExtractedCandidates(USER, List.of(candidate(EVIDENCE_TEXT)));

        // needs_review 事实不能被确认规则之外的方式消费：准入列表为空
        assertThat(service.factsForResumeVersion(USER, RESUME_VERSION)).isEmpty();
        // 领域层没有"AI 自动确认"入口：从 needs_review 只能经用户 confirm/reject
        assertThat(claims.size()).isEqualTo(1);
    }

    @Test
    @DisplayName("重复抽取：同用户同类型同文本不再创建第二条（不重复建族）")
    void duplicateExtractionSkipped() {
        service.submitExtractedCandidates(USER, List.of(candidate(EVIDENCE_TEXT)));
        List<ClaimService.CreatedFact> second =
                service.submitExtractedCandidates(USER, List.of(candidate(EVIDENCE_TEXT)));

        assertThat(second).isEmpty();
        assertThat(claims.size()).isEqualTo(1);
    }

    @Test
    @DisplayName("同批次内重复候选同样跳过")
    void duplicateWithinBatchSkipped() {
        List<ClaimService.CreatedFact> created = service.submitExtractedCandidates(
                USER, List.of(candidate(EVIDENCE_TEXT), candidate(EVIDENCE_TEXT)));

        assertThat(created).hasSize(1);
        assertThat(claims.size()).isEqualTo(1);
    }

    @Test
    @DisplayName("用户隔离：同文本不同用户各自建族，互不可见")
    void usersAreIsolated() {
        List<ClaimService.CreatedFact> mine =
                service.submitExtractedCandidates(USER, List.of(candidate(EVIDENCE_TEXT)));
        List<ClaimService.CreatedFact> theirs =
                service.submitExtractedCandidates(OTHER, List.of(candidate(EVIDENCE_TEXT)));

        assertThat(claims.size()).isEqualTo(2);
        assertThat(claims.findByClaimIdAndUserId(mine.get(0).claimId(), OTHER)).isEmpty();
        assertThat(claims.findByClaimIdAndUserId(theirs.get(0).claimId(), USER)).isEmpty();
        assertThat(service.factsForResumeVersion(OTHER, RESUME_VERSION)).isEmpty();
    }

    @Test
    @DisplayName("pending_identity 整族排除：已确认也进不了匹配（规则不因 AI 入库改变）")
    void pendingIdentityFamilyExcluded() {
        ClaimService serviceWithPending = new ClaimService(claims, evidence,
                new InMemoryClaimAuditLog(),
                // 注册表无法预知 AI 新 family 的 ID——用"确认后补登记"模拟：
                // registry 由配置承载，本用例通过另一条 pending 候选验证排除语义
                new ConfiguredClaimFamilyIdentityRegistry(List.of()),
                Clock.fixed(NOW, ZoneOffset.UTC));
        List<ClaimService.CreatedFact> created =
                serviceWithPending.submitExtractedCandidates(USER, List.of(candidate(EVIDENCE_TEXT)));
        String familyId = created.get(0).claimFamilyId();

        // 用户确认后是 verified
        serviceWithPending.confirm(USER, created.get(0).claimId());
        assertThat(serviceWithPending.factsForResumeVersion(USER, RESUME_VERSION)).hasSize(1);

        // 一旦该族被登记为 pending_identity：整族排除，即使 verified
        ClaimService serviceExcluding = new ClaimService(claims, evidence,
                new InMemoryClaimAuditLog(),
                new ConfiguredClaimFamilyIdentityRegistry(List.of(familyId)),
                Clock.fixed(NOW, ZoneOffset.UTC));
        assertThat(serviceExcluding.factsForResumeVersion(USER, RESUME_VERSION)).isEmpty();
    }

    @Test
    @DisplayName("D-1 同族最新版本规则保持不变：最新版本未确认时整族缺席，不回退消费旧版")
    void latestVersionRuleUnchanged() {
        List<ClaimService.CreatedFact> created =
                service.submitExtractedCandidates(USER, List.of(candidate(EVIDENCE_TEXT)));
        String claimId = created.get(0).claimId();
        service.confirm(USER, claimId);
        assertThat(service.factsForResumeVersion(USER, RESUME_VERSION)).hasSize(1);

        // 追加新版本（用户修改）：最新版本 needs_review → 整族缺席，不回退
        Claim v2 = service.modify(USER, claimId, "熟悉 Java 与 Spring Boot 及 Redis");
        assertThat(v2.versionNo()).isEqualTo(2);
        assertThat(service.factsForResumeVersion(USER, RESUME_VERSION)).isEmpty();
    }

    @Test
    @DisplayName("确认 AI 候选走用户动作：确认后带证据进入匹配准入")
    void userConfirmAdmitsExtractedFact() {
        List<ClaimService.CreatedFact> created =
                service.submitExtractedCandidates(USER, List.of(candidate(EVIDENCE_TEXT)));
        service.confirm(USER, created.get(0).claimId());

        assertThat(service.factsForResumeVersion(USER, RESUME_VERSION)).hasSize(1);
        assertThat(service.factsForResumeVersion(USER, RESUME_VERSION).get(0)
                .evidence().get(0).evidenceType()).isEqualTo(EvidenceType.RESUME_EXCERPT);
    }

    @Test
    @DisplayName("置信度小数位超过 3：归一到 3 位（DECIMAL 列约束）")
    void confidenceNormalizedToThreeDecimals() {
        ClaimService.ExtractedCandidate withConfidence = new ClaimService.ExtractedCandidate(
                ClaimType.SKILL, EVIDENCE_TEXT, new java.math.BigDecimal("0.123456"),
                RESUME_VERSION, EVIDENCE_TEXT, LOCATOR);
        List<ClaimService.CreatedFact> created =
                service.submitExtractedCandidates(USER, List.of(withConfidence));

        Claim claim = claims.findByClaimIdAndUserId(created.get(0).claimId(), USER).orElseThrow();
        assertThat(claim.confidence()).isEqualByComparingTo(new java.math.BigDecimal("0.123"));
        assertThat(claim.confidence().stripTrailingZeros().scale()).isLessThanOrEqualTo(3);
    }

    @Test
    @DisplayName("证据文本空白：前置校验拒绝，整批不落库")
    void blankEvidenceRejected() {
        ClaimService.ExtractedCandidate bad = new ClaimService.ExtractedCandidate(
                ClaimType.SKILL, EVIDENCE_TEXT, null, RESUME_VERSION, "  ",
                new ClaimLocator(null, 1, 0, 1));
        assertThatThrownBy(() -> service.submitExtractedCandidates(USER, List.of(bad)))
                .isInstanceOf(BusinessException.class)
                .satisfies(ex -> assertThat(((BusinessException) ex).errorCode())
                        .isEqualTo(ApiErrorCode.INVALID_ARGUMENT));
        assertThat(claims.size()).isZero();
        assertThat(evidence.size()).isZero();
    }
}
