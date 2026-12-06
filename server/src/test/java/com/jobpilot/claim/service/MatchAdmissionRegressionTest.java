package com.jobpilot.claim.service;

import static org.assertj.core.api.Assertions.assertThat;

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
import com.jobpilot.claim.domain.ClaimType;
import com.jobpilot.claim.domain.ClaimVerificationStatus;
import com.jobpilot.claim.domain.EvidenceType;
import com.jobpilot.claim.repository.InMemoryClaimEvidenceRepository;
import com.jobpilot.claim.repository.InMemoryClaimRepository;
import com.jobpilot.common.api.ApiErrorCode;
import com.jobpilot.common.exception.BusinessException;

/**
 * E.5-D 回归测试：Claim Family 重复识别 / 竞态安全 / D-1 与 D-2 语义不回归。
 *
 * <p>覆盖提示词要求的全部场景：
 * <ul>
 *   <li>D-1：v1 verified + v2（needs_review / rejected / verified）三态；</li>
 *   <li>D-2：user_statement 随本人参与所有匹配、受 D-1 约束、跨用户隔离；</li>
 *   <li>证据来源展示（resume_excerpt vs user_statement）；</li>
 *   <li>竞态：拒绝后重抽不复活、修改后重抽不回滚旧文本、相似事实不合并。</li>
 * </ul>
 */
class MatchAdmissionRegressionTest {

    private static final long USER = 7L;

    private static final long OTHER = 8L;

    private static final Instant NOW = Instant.parse("2026-11-27T12:00:00Z");

    private static final long VERSION_A = 101L;

    private static final long VERSION_B = 102L;

    private static final String JAVA_LINE = "熟悉 Java";

    private static final ClaimLocator LOCATOR = new ClaimLocator(null, 1, 0, JAVA_LINE.length());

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

    private List<ClaimService.CreatedFact> extract(String text, long resumeVersionId) {
        ClaimLocator locator = new ClaimLocator(null, 1, 0, text.length());
        return service.submitExtractedCandidates(USER, List.of(
                new ClaimService.ExtractedCandidate(
                        ClaimType.SKILL, text, null, resumeVersionId, text, locator)));
    }

    private void confirm(long userId, String claimId) {
        service.confirm(userId, claimId);
    }

    private List<String> admittedTexts(long userId, long resumeVersionId) {
        return service.factsForResumeVersion(userId, resumeVersionId).stream()
                .map(fact -> fact.claim().claimText())
                .toList();
    }

    // ------------------------------------------------------------------
    // D-1：同族最新版本驱动
    // ------------------------------------------------------------------

    @Test
    @DisplayName("D-1①：v1 verified，v2 needs_review → 不消费 v1（整族缺席）")
    void v1VerifiedV2NeedsReviewExcludesFamily() {
        List<ClaimService.CreatedFact> created = extract(JAVA_LINE, VERSION_A);
        confirm(USER, created.get(0).claimId());
        service.modify(USER, created.get(0).claimId(), "熟悉 Java 与 Spring Boot");

        assertThat(admittedTexts(USER, VERSION_A)).isEmpty();
    }

    @Test
    @DisplayName("D-1②：v1 verified，v2 rejected → 不消费 v1（整族缺席，绝不回退）")
    void v1VerifiedV2RejectedExcludesFamily() {
        List<ClaimService.CreatedFact> created = extract(JAVA_LINE, VERSION_A);
        confirm(USER, created.get(0).claimId());
        Claim v2 = service.modify(USER, created.get(0).claimId(), "熟悉 Java 与 Spring Boot");
        service.reject(USER, v2.claimId());

        assertThat(admittedTexts(USER, VERSION_A)).isEmpty();
        assertThat(claims.findByClaimIdAndUserId(v2.claimId(), USER).orElseThrow()
                .verificationStatus()).isEqualTo(ClaimVerificationStatus.REJECTED);
    }

    @Test
    @DisplayName("D-1③：v1 verified，v2 verified → 只消费 v2")
    void v1AndV2VerifiedConsumesLatestOnly() {
        List<ClaimService.CreatedFact> created = extract(JAVA_LINE, VERSION_A);
        confirm(USER, created.get(0).claimId());
        Claim v2 = service.modify(USER, created.get(0).claimId(), "熟悉 Java 与 Spring Boot");
        confirm(USER, v2.claimId());

        List<String> admitted = admittedTexts(USER, VERSION_A);
        assertThat(admitted).containsExactly("熟悉 Java 与 Spring Boot");
        assertThat(admitted).doesNotContain(JAVA_LINE);
    }

    // ------------------------------------------------------------------
    // D-2：用户陈述画像
    // ------------------------------------------------------------------

    @Test
    @DisplayName("D-2①：已确认 user_statement 参与该用户不同简历版本的所有匹配")
    void verifiedStatementParticipatesAcrossVersions() {
        Claim statement = service.submitStatement(
                USER, new ClaimService.SubmitStatement(ClaimType.SKILL, "掌握 Go 语言"));
        confirm(USER, statement.claimId());

        assertThat(admittedTexts(USER, VERSION_A)).containsExactly("掌握 Go 语言");
        assertThat(admittedTexts(USER, VERSION_B)).containsExactly("掌握 Go 语言");
    }

    @Test
    @DisplayName("D-2②：user_statement 最新版本未确认 → 不参与（遵循 D-1）")
    void unconfirmedLatestStatementExcluded() {
        Claim statement = service.submitStatement(
                USER, new ClaimService.SubmitStatement(ClaimType.SKILL, "掌握 Go 语言"));
        confirm(USER, statement.claimId());
        service.modify(USER, statement.claimId(), "掌握 Go 语言与 Docker");

        assertThat(admittedTexts(USER, VERSION_A)).isEmpty();
        assertThat(admittedTexts(USER, VERSION_B)).isEmpty();
    }

    @Test
    @DisplayName("D-2③：pending_identity 即使 verified 也不参与")
    void pendingIdentityEvenVerifiedExcluded() {
        Claim statement = service.submitStatement(
                USER, new ClaimService.SubmitStatement(ClaimType.SKILL, "掌握 Go 语言"));
        confirm(USER, statement.claimId());

        ClaimService excluding = new ClaimService(claims, evidence, new InMemoryClaimAuditLog(),
                new ConfiguredClaimFamilyIdentityRegistry(
                        List.of(statement.claimFamilyId())),
                Clock.fixed(NOW, ZoneOffset.UTC));
        assertThat(excluding.factsForResumeVersion(USER, VERSION_A)).isEmpty();
        assertThat(excluding.factsForResumeVersion(USER, VERSION_B)).isEmpty();
    }

    @Test
    @DisplayName("D-2④：其他用户的事实不可见、不可消费")
    void otherUsersFactsInvisible() {
        Claim statement = service.submitStatement(
                USER, new ClaimService.SubmitStatement(ClaimType.SKILL, "掌握 Go 语言"));
        confirm(USER, statement.claimId());

        assertThat(admittedTexts(OTHER, VERSION_A)).isEmpty();
        assertThat(admittedTexts(OTHER, VERSION_B)).isEmpty();
    }

    @Test
    @DisplayName("D-2⑤：用户陈述不得伪造简历字符锚点（statement 证据无 resumeVersionId/locator）")
    void statementEvidenceNeverFabricatesResumeAnchors() {
        Claim statement = service.submitStatement(
                USER, new ClaimService.SubmitStatement(ClaimType.SKILL, "掌握 Go 语言"));
        confirm(USER, statement.claimId());

        ClaimEvidence row = evidence.findByClaim(USER, statement.claimId()).get(0);
        assertThat(row.evidenceType()).isEqualTo(EvidenceType.USER_STATEMENT);
        assertThat(row.resumeVersionId()).isNull();
        assertThat(row.locator()).isNull();
        assertThat(row.statementSource()).isNotNull();
    }

    // ------------------------------------------------------------------
    // 证据来源展示
    // ------------------------------------------------------------------

    @Test
    @DisplayName("证据来源展示：简历摘录与用户陈述类型正确、互不混淆")
    void evidenceSourceDisplayedCorrectly() {
        List<ClaimService.CreatedFact> created = extract(JAVA_LINE, VERSION_A);
        confirm(USER, created.get(0).claimId());

        Claim statement = service.submitStatement(
                USER, new ClaimService.SubmitStatement(ClaimType.SKILL, "掌握 Go 语言"));
        confirm(USER, statement.claimId());

        List<ClaimService.AdmittedFact> admitted = service.factsForResumeVersion(USER, VERSION_A);
        assertThat(admitted).hasSize(2);
        for (ClaimService.AdmittedFact fact : admitted) {
            if (fact.claim().sourceType() == com.jobpilot.claim.domain.ClaimSourceType.AI_EXTRACTED) {
                assertThat(fact.evidence().get(0).evidenceType())
                        .isEqualTo(EvidenceType.RESUME_EXCERPT);
                assertThat(fact.evidence().get(0).resumeVersionId()).isEqualTo(VERSION_A);
            } else {
                assertThat(fact.evidence().get(0).evidenceType())
                        .isEqualTo(EvidenceType.USER_STATEMENT);
                assertThat(fact.evidence().get(0).resumeVersionId()).isNull();
            }
        }
    }

    // ------------------------------------------------------------------
    // 快照不可变（Claim 层面）
    // ------------------------------------------------------------------

    @Test
    @DisplayName("修改不改变既有版本行：v1 原样保留（旧匹配快照引用的内容不变）")
    void modifyKeepsOldVersionRowIntact() {
        List<ClaimService.CreatedFact> created = extract(JAVA_LINE, VERSION_A);
        confirm(USER, created.get(0).claimId());
        Claim v1Before = claims.findByClaimIdAndUserId(created.get(0).claimId(), USER).orElseThrow();

        service.modify(USER, created.get(0).claimId(), "熟悉 Java 与 Spring Boot");

        Claim v1After = claims.findByClaimIdAndUserId(created.get(0).claimId(), USER).orElseThrow();
        assertThat(v1After.claimText()).isEqualTo(v1Before.claimText());
        assertThat(v1After.claimTextHash()).isEqualTo(v1Before.claimTextHash());
        assertThat(v1After.verificationStatus()).isEqualTo(v1Before.verificationStatus());
        assertThat(v1After.createdAt()).isEqualTo(v1Before.createdAt());
        assertThat(v1After.versionNo()).isEqualTo(1);
    }

    // ------------------------------------------------------------------
    // 抽取竞态
    // ------------------------------------------------------------------

    @Test
    @DisplayName("竞态①：用户拒绝后重复抽取相同内容 → 不复活（保持 rejected）")
    void rejectedClaimNotReactivatedByReExtraction() {
        List<ClaimService.CreatedFact> created = extract(JAVA_LINE, VERSION_A);
        String claimId = created.get(0).claimId();
        service.reject(USER, claimId);

        List<ClaimService.CreatedFact> again = extract(JAVA_LINE, VERSION_A);
        assertThat(again).isEmpty();
        assertThat(claims.findByClaimIdAndUserId(claimId, USER).orElseThrow()
                .verificationStatus()).isEqualTo(ClaimVerificationStatus.REJECTED);
        assertThat(admittedTexts(USER, VERSION_A)).isEmpty();
    }

    @Test
    @DisplayName("竞态②：用户修改后旧抽取结果再次返回 → 不重建旧文本、不覆盖新版本")
    void modifiedClaimNotOverwrittenByReExtraction() {
        List<ClaimService.CreatedFact> created = extract(JAVA_LINE, VERSION_A);
        confirm(USER, created.get(0).claimId());
        Claim v2 = service.modify(USER, created.get(0).claimId(), "熟悉 Java 与 Spring Boot");

        // 旧抽取任务（仍产出 v1 文本）此刻返回
        List<ClaimService.CreatedFact> again = extract(JAVA_LINE, VERSION_A);
        assertThat(again).isEmpty();
        // v2 原样保留，未被覆盖
        assertThat(claims.findByClaimIdAndUserId(v2.claimId(), USER).orElseThrow()
                .claimText()).isEqualTo("熟悉 Java 与 Spring Boot");
        assertThat(claims.size()).isEqualTo(2); // v1 + v2，没有第三行
    }

    @Test
    @DisplayName("竞态③：相似但不同文本的事实 → 各自成族，不擅自合并")
    void similarButDifferentTextsStaySeparateFamilies() {
        List<ClaimService.CreatedFact> first = extract(JAVA_LINE, VERSION_A);
        List<ClaimService.CreatedFact> second =
                extract("熟悉 Java 与 Spring Boot", VERSION_B);

        assertThat(first).hasSize(1);
        assertThat(second).hasSize(1);
        assertThat(second.get(0).claimFamilyId())
                .isNotEqualTo(first.get(0).claimFamilyId());
    }

    @Test
    @DisplayName("竞态④：不同简历版本的相同文本 → 识别为已有事实（不重复建族）")
    void sameTextAcrossVersionsReusesExistingFact() {
        List<ClaimService.CreatedFact> first = extract(JAVA_LINE, VERSION_A);
        confirm(USER, first.get(0).claimId());

        List<ClaimService.CreatedFact> second = extract(JAVA_LINE, VERSION_B);
        assertThat(second).isEmpty();
        assertThat(claims.size()).isEqualTo(1);
    }

    // ------------------------------------------------------------------
    // 拒绝动作语义
    // ------------------------------------------------------------------

    @Test
    @DisplayName("拒绝永不创建确认类证据")
    void rejectNeverCreatesEvidence() {
        List<ClaimService.CreatedFact> created = extract(JAVA_LINE, VERSION_A);
        service.reject(USER, created.get(0).claimId());

        // 摘录证据在抽取时已写入，但确认类（user_statement）证据不存在
        assertThat(evidence.findByClaim(USER, created.get(0).claimId()))
                .allSatisfy(row -> assertThat(row.evidenceType())
                        .isEqualTo(EvidenceType.RESUME_EXCERPT));
        assertThat(evidence.findCurrentByType(USER, EvidenceType.USER_STATEMENT)).isEmpty();
    }

    @Test
    @DisplayName("无证据不能确认（AI 类无摘录证据时 42203）")
    void confirmWithoutEvidenceRejected() {
        // 用户提交（无证据）后直接确认——对 USER_PROVIDED 会生成陈述证据，
        // 对 AI 类必须已有摘录证据；本用例验证 AI 类分支的 fail-closed：
        Claim claim = claims.insert(new com.jobpilot.claim.repository.ClaimRepository.NewClaim(
                USER, "cf_testfam", "c_testfam_v1", 1, ClaimType.SKILL, JAVA_LINE,
                com.jobpilot.claim.domain.ClaimIds.sha256Hex(JAVA_LINE),
                com.jobpilot.claim.domain.ClaimSourceType.AI_EXTRACTED,
                ClaimVerificationStatus.NEEDS_REVIEW, null, null));
        assertThatThrownByConfirm(claim.claimId());
    }

    private void assertThatThrownByConfirm(String claimId) {
        try {
            service.confirm(USER, claimId);
            throw new AssertionError("应当拒绝确认（42203）");
        } catch (BusinessException ex) {
            assertThat(ex.errorCode()).isEqualTo(ApiErrorCode.CLAIM_EVIDENCE_MISSING);
        }
    }
}
