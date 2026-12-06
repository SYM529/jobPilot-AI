package com.jobpilot.application.verify;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import com.jobpilot.application.domain.ApplicationVersion;
import com.jobpilot.application.domain.ApplicationVersionCause;
import com.jobpilot.application.domain.ApplicationVersionKind;
import com.jobpilot.application.domain.GenerationClaimRefRole;
import com.jobpilot.application.repository.GenerationClaimRefRepository;
import com.jobpilot.application.service.ApplicationMaterialStore;
import com.jobpilot.claim.audit.InMemoryClaimAuditLog;
import com.jobpilot.claim.domain.ClaimIds;
import com.jobpilot.claim.domain.ClaimSourceType;
import com.jobpilot.claim.domain.ClaimType;
import com.jobpilot.claim.domain.ClaimVerificationStatus;
import com.jobpilot.claim.domain.EvidenceType;
import com.jobpilot.claim.domain.StatementSource;
import com.jobpilot.claim.repository.ClaimEvidenceRepository;
import com.jobpilot.claim.repository.ClaimRepository;
import com.jobpilot.claim.repository.InMemoryClaimEvidenceRepository;
import com.jobpilot.claim.repository.InMemoryClaimRepository;
import com.jobpilot.claim.service.ClaimService;
import com.jobpilot.claim.service.ConfiguredClaimFamilyIdentityRegistry;
import com.jobpilot.common.api.ApiErrorCode;
import com.jobpilot.common.exception.BusinessException;

/**
 * 材料核验测试（phase-d-claims-verifier §3 / §3c）。
 *
 * <p>覆盖五个核验反例（参与→主导、团队→个人、数字夸大、日期改变、技能夸大）、
 * 正案例、无引用/无引用事实行 → needs_review、未验证/无证据/跨用户 → failed、
 * pending_identity 排除、跨用户版本 40410、空正文。
 */
class MaterialVerifierTest {

    private static final long OWNER = 7L;

    private static final long OTHER = 8L;

    private static final long APPLICATION_ID = 21L;

    private static final Instant NOW = Instant.parse("2026-12-06T00:00:00Z");

    private static final Clock CLOCK = Clock.fixed(NOW, ZoneOffset.UTC);

    private ApplicationMaterialStore store;

    private InMemoryClaimRepository claimRows;

    private InMemoryClaimEvidenceRepository evidenceRows;

    private ClaimService claimService;

    private MaterialVerifier verifier;

    @BeforeEach
    void setUp() {
        store = new ApplicationMaterialStore(CLOCK);
        claimRows = new InMemoryClaimRepository();
        evidenceRows = new InMemoryClaimEvidenceRepository();
        claimService = new ClaimService(claimRows, evidenceRows, new InMemoryClaimAuditLog(),
                new ConfiguredClaimFamilyIdentityRegistry(List.of()), CLOCK);
        verifier = new MaterialVerifier(store, store, claimService,
                new StructuralSemanticReviewer(), CLOCK);
    }

    @Test
    @DisplayName("正案例：引用、数字一致、原文逐字 → passed")
    void referencedVerbatimFactPasses() {
        String text = "使用 PyTorch 参与构建 X，准确率 92%";
        String claimId = seedClaim("cf_p", "c_p_v1", text, ClaimVerificationStatus.VERIFIED);
        String evidenceId = seedStatement(claimId, "cf_p", text);
        ApplicationVersion version = seedVersion(
                "尊敬的招聘负责人：\n\n- " + text + "\n");
        saveRef(version, claimId, evidenceId);

        VerificationReport report = verifier.verify(OWNER, APPLICATION_ID, version.id());

        assertEquals(VerificationStatus.PASSED, report.status());
        assertTrue(report.programCheck().errors().isEmpty());
        assertTrue(report.programCheck().warnings().isEmpty());
        assertTrue(report.programCheck().unverifiedTokens().isEmpty());
        assertEquals(VerificationReport.SemanticMode.STRUCTURAL_ONLY,
                report.semanticReview().mode());
        assertEquals(VerificationReport.SemanticReviewStatus.CLEAN,
                report.semanticReview().status());
        assertTrue(report.semanticReview().note().contains("LLM"));
        assertEquals(version.contentHash(), report.contentHash());
        assertEquals(version.id(), report.versionId());
    }

    @Test
    @DisplayName("案例1 参与→主导：正文改写 Claim 原文 → failed")
    void scopeInflationFails() {
        String claimText = "作为团队成员参与 X 系统开发";
        VerificationReport report = verifyWithContent(claimText, "- Led the development of X");

        assertEquals(VerificationStatus.FAILED, report.status());
        assertFalse(report.programCheck().errors().isEmpty());
    }

    @Test
    @DisplayName("案例2 团队→个人：个人成果改写 → failed")
    void teamToIndividualFails() {
        String claimText = "团队将 QPS 提升至 1200";
        VerificationReport report = verifyWithContent(claimText, "- I improved QPS to 1200");

        assertEquals(VerificationStatus.FAILED, report.status());
        assertFalse(report.programCheck().errors().isEmpty());
    }

    @Test
    @DisplayName("案例3 数字夸大：99% 不在引用事实中 → failed")
    void numberInflationFails() {
        String claimText = "准确率 92%";
        VerificationReport report = verifyWithContent(claimText, "- 准确率 99%");

        assertEquals(VerificationStatus.FAILED, report.status());
        assertTrue(report.programCheck().errors().stream()
                .anyMatch(error -> error.contains("99%")));
    }

    @Test
    @DisplayName("案例4 日期改变：2022 不在引用事实中 → failed")
    void dateChangeFails() {
        String claimText = "2023-01 至 2024-06";
        VerificationReport report = verifyWithContent(claimText, "- 2022-01 至 2024-12");

        assertEquals(VerificationStatus.FAILED, report.status());
        assertTrue(report.programCheck().errors().stream()
                .anyMatch(error -> error.contains("2022")));
    }

    @Test
    @DisplayName("案例5 技能夸大：熟悉→专家改写 → failed")
    void skillInflationFails() {
        String claimText = "熟悉 PyTorch";
        VerificationReport report = verifyWithContent(claimText, "- PyTorch 专家（expert-level）");

        assertEquals(VerificationStatus.FAILED, report.status());
        assertFalse(report.programCheck().errors().isEmpty());
    }

    @Test
    @DisplayName("无引用事实行：可追溯行通过，额外行标 unverified → needs_review")
    void unreferencedLineNeedsReview() {
        String text = "熟悉 Java";
        String claimId = seedClaim("cf_java", "c_java_v1", text, ClaimVerificationStatus.VERIFIED);
        String evidenceId = seedStatement(claimId, "cf_java", text);
        ApplicationVersion version = seedVersion("- " + text + "\n- 精通 Kubernetes\n");
        saveRef(version, claimId, evidenceId);

        VerificationReport report = verifier.verify(OWNER, APPLICATION_ID, version.id());

        assertEquals(VerificationStatus.NEEDS_REVIEW, report.status());
        assertEquals(List.of("精通 Kubernetes"), report.programCheck().unverifiedTokens());
        assertEquals(VerificationReport.SemanticReviewStatus.UNCERTAIN,
                report.semanticReview().status());
    }

    @Test
    @DisplayName("引用快照为空：所有事实行无法追溯 → needs_review")
    void emptyRefsNeedsReview() {
        ApplicationVersion version = seedVersion("- 熟悉 Java\n");

        VerificationReport report = verifier.verify(OWNER, APPLICATION_ID, version.id());

        assertEquals(VerificationStatus.NEEDS_REVIEW, report.status());
        assertFalse(report.programCheck().warnings().isEmpty());
        assertFalse(report.programCheck().unverifiedTokens().isEmpty());
    }

    @Test
    @DisplayName("Claim 未验证（needs_review）→ failed")
    void unverifiedClaimFails() {
        String text = "熟悉 Java";
        String claimId = seedClaim(
                "cf_java", "c_java_v1", text, ClaimVerificationStatus.NEEDS_REVIEW);
        String evidenceId = seedStatement(claimId, "cf_java", text);
        ApplicationVersion version = seedVersion("- " + text + "\n");
        saveRef(version, claimId, evidenceId);

        VerificationReport report = verifier.verify(OWNER, APPLICATION_ID, version.id());

        assertEquals(VerificationStatus.FAILED, report.status());
        assertTrue(report.programCheck().errors().stream()
                .anyMatch(error -> error.contains("needs_review")));
    }

    @Test
    @DisplayName("Claim 无当前有效证据 → failed")
    void missingEvidenceFails() {
        String text = "熟悉 Java";
        String claimId = seedClaim("cf_java", "c_java_v1", text, ClaimVerificationStatus.VERIFIED);
        ApplicationVersion version = seedVersion("- " + text + "\n");
        saveRef(version, claimId, null);

        VerificationReport report = verifier.verify(OWNER, APPLICATION_ID, version.id());

        assertEquals(VerificationStatus.FAILED, report.status());
        assertTrue(report.programCheck().errors().stream()
                .anyMatch(error -> error.contains("证据")));
    }

    @Test
    @DisplayName("跨用户引用：他人 Claim 不可见 → failed（不泄露存在性）")
    void crossUserClaimFails() {
        String text = "熟悉 Java";
        String otherClaimId = seedClaim(OTHER, "cf_java", "c_java_v1", text,
                ClaimVerificationStatus.VERIFIED);
        ApplicationVersion version = seedVersion("- " + text + "\n");
        saveRef(version, otherClaimId, null);

        VerificationReport report = verifier.verify(OWNER, APPLICATION_ID, version.id());

        assertEquals(VerificationStatus.FAILED, report.status());
        assertTrue(report.programCheck().errors().stream()
                .anyMatch(error -> error.contains("跨用户")));
    }

    @Test
    @DisplayName("pending_identity 事实族 → failed")
    void pendingIdentityFails() {
        String text = "熟悉 Java";
        String claimId = seedClaim(
                "cf_pending", "c_pending_v1", text, ClaimVerificationStatus.VERIFIED);
        String evidenceId = seedStatement(claimId, "cf_pending", text);
        ApplicationVersion version = seedVersion("- " + text + "\n");
        saveRef(version, claimId, evidenceId);

        ClaimService pendingService = new ClaimService(
                claimRows, evidenceRows, new InMemoryClaimAuditLog(),
                new ConfiguredClaimFamilyIdentityRegistry(List.of("cf_pending")), CLOCK);
        MaterialVerifier pendingVerifier = new MaterialVerifier(store, store, pendingService,
                new StructuralSemanticReviewer(), CLOCK);

        VerificationReport report =
                pendingVerifier.verify(OWNER, APPLICATION_ID, version.id());

        assertEquals(VerificationStatus.FAILED, report.status());
        assertTrue(report.programCheck().errors().stream()
                .anyMatch(error -> error.contains("pending_identity")));
    }

    @Test
    @DisplayName("跨用户版本 → 40410")
    void crossUserVersionThrows40410() {
        ApplicationVersion version = seedVersion("- 熟悉 Java\n");

        BusinessException error = assertThrows(BusinessException.class,
                () -> verifier.verify(OTHER, APPLICATION_ID, version.id()));
        assertEquals(ApiErrorCode.APPLICATION_VERSION_NOT_FOUND, error.errorCode());
    }

    @Test
    @DisplayName("空正文 → failed")
    void blankContentFails() {
        ApplicationVersion version = seedVersion("   \n");

        VerificationReport report = verifier.verify(OWNER, APPLICATION_ID, version.id());

        assertEquals(VerificationStatus.FAILED, report.status());
        assertTrue(report.programCheck().errors().stream()
                .anyMatch(error -> error.contains("正文为空")));
    }

    // ------------------------------------------------------------------
    // 测试夹具
    // ------------------------------------------------------------------

    private VerificationReport verifyWithContent(String claimText, String bulletLine) {
        String claimId = seedClaim("cf_x", "c_x_v1", claimText, ClaimVerificationStatus.VERIFIED);
        String evidenceId = seedStatement(claimId, "cf_x", claimText);
        ApplicationVersion version = seedVersion(bulletLine + "\n");
        saveRef(version, claimId, evidenceId);
        return verifier.verify(OWNER, APPLICATION_ID, version.id());
    }

    private String seedClaim(
            String familyId, String claimId, String text, ClaimVerificationStatus status) {
        return seedClaim(OWNER, familyId, claimId, text, status);
    }

    private String seedClaim(
            long userId, String familyId, String claimId, String text,
            ClaimVerificationStatus status) {
        claimRows.insert(new ClaimRepository.NewClaim(
                userId, familyId, claimId, 1, ClaimType.SKILL, text,
                ClaimIds.sha256Hex(text), ClaimSourceType.RESUME_PARSED,
                status, null, null));
        return claimId;
    }

    private String seedStatement(String claimId, String familyId, String text) {
        String evidenceId = "ev_" + claimId;
        evidenceRows.insert(new ClaimEvidenceRepository.NewEvidence(
                OWNER, claimId, familyId, null, evidenceId, EvidenceType.USER_STATEMENT,
                text, null, StatementSource.REVIEW_QUEUE, NOW, 100L,
                null, null, null, null));
        return evidenceId;
    }

    private ApplicationVersion seedVersion(String content) {
        return store.appendVersion(
                OWNER, APPLICATION_ID, ApplicationVersionKind.COVER, content,
                ApplicationVersionCause.CREATE, "test-verifier");
    }

    private void saveRef(ApplicationVersion version, String claimId, String evidenceId) {
        store.save(OWNER, version.id(), List.of(
                new GenerationClaimRefRepository.NewRef(
                        0, claimId, evidenceId, GenerationClaimRefRole.PRIMARY)));
    }
}
