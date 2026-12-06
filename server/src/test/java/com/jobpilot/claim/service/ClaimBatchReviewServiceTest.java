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
import com.jobpilot.claim.domain.ClaimType;
import com.jobpilot.claim.domain.ClaimVerificationStatus;
import com.jobpilot.claim.domain.EvidenceType;
import com.jobpilot.claim.repository.InMemoryClaimEvidenceRepository;
import com.jobpilot.claim.repository.InMemoryClaimRepository;
import com.jobpilot.common.api.ApiErrorCode;
import com.jobpilot.common.exception.BusinessException;

/**
 * 批量审核测试（E.5-E）。
 *
 * <p>覆盖：全部确认、全部拒绝、部分成功、重复请求防护、已拒绝不复活、
 * 过期版本防护、跨用户不可操作、pending_identity 正确处理。
 * 每条都走真实 ClaimService（审计/CAS/证据语义与单条一致）。
 */
class ClaimBatchReviewServiceTest {

    private static final long USER = 7L;

    private static final long OTHER = 8L;

    private static final Instant NOW = Instant.parse("2026-11-27T12:00:00Z");

    private static final String RESUME_TEXT = "专业技能：\n熟悉 Java\n熟悉 Redis\n";

    private InMemoryClaimRepository claims;

    private InMemoryClaimEvidenceRepository evidence;

    private ClaimService claimService;

    private ClaimBatchReviewService batchService;

    @BeforeEach
    void setUp() {
        claims = new InMemoryClaimRepository();
        claims.setFixedCreatedAt(NOW);
        evidence = new InMemoryClaimEvidenceRepository();
        evidence.setFixedCreatedAt(NOW);
        claimService = new ClaimService(claims, evidence, new InMemoryClaimAuditLog(),
                new ConfiguredClaimFamilyIdentityRegistry(List.of()),
                Clock.fixed(NOW, ZoneOffset.UTC));
        batchService = new ClaimBatchReviewService(claimService);
    }

    /** 经 E.5-C 链路创建带摘录证据的 AI 候选。 */
    private String createExtractedClaim(String text) {
        List<ClaimService.CreatedFact> created = claimService.submitExtractedCandidates(
                USER, List.of(new ClaimService.ExtractedCandidate(
                        ClaimType.SKILL, text, null, 101L, text,
                        new ClaimLocator(null, 1, RESUME_TEXT.indexOf(text),
                                RESUME_TEXT.indexOf(text) + text.length()))));
        return created.get(0).claimId();
    }

    private String createUserStatement(String text) {
        return claimService.submitStatement(
                USER, new ClaimService.SubmitStatement(ClaimType.SKILL, text)).claimId();
    }

    @Test
    @DisplayName("批量确认：多条候选全部进入 verified（审计/证据语义与单条一致）")
    void batchConfirmAll() {
        String a = createExtractedClaim("熟悉 Java");
        String b = createUserStatement("掌握 Go 语言");

        ClaimBatchReviewService.BatchResult result = batchService.review(
                USER, ClaimBatchReviewService.Action.CONFIRM, List.of(a, b));

        assertThat(result.succeeded()).isEqualTo(2);
        assertThat(result.failed()).isZero();
        assertThat(result.results()).allSatisfy(item -> {
            assertThat(item.success()).isTrue();
            assertThat(item.verificationStatus()).isEqualTo("verified");
        });
        // AI 类：摘录证据保留；陈述类：确认生成陈述证据
        assertThat(evidence.findCurrentByClaimIds(USER, List.of(a, b))).hasSize(2);
        assertThat(claims.findByClaimIdAndUserId(a, USER).orElseThrow().verificationStatus())
                .isEqualTo(ClaimVerificationStatus.VERIFIED);
    }

    @Test
    @DisplayName("批量拒绝：全部进入 rejected，不创建确认类证据")
    void batchRejectAll() {
        String a = createExtractedClaim("熟悉 Java");
        String b = createUserStatement("掌握 Go 语言");

        ClaimBatchReviewService.BatchResult result = batchService.review(
                USER, ClaimBatchReviewService.Action.REJECT, List.of(a, b));

        assertThat(result.succeeded()).isEqualTo(2);
        assertThat(claims.findByClaimIdAndUserId(a, USER).orElseThrow().verificationStatus())
                .isEqualTo(ClaimVerificationStatus.REJECTED);
        assertThat(claims.findByClaimIdAndUserId(b, USER).orElseThrow().verificationStatus())
                .isEqualTo(ClaimVerificationStatus.REJECTED);
        // 拒绝不创建 user_statement 证据
        assertThat(evidence.findCurrentByType(USER, EvidenceType.USER_STATEMENT)).isEmpty();
    }

    @Test
    @DisplayName("部分成功：已确认的条目再确认 → 40906 失败项，其余成功")
    void partialSuccessRecorded() {
        String a = createExtractedClaim("熟悉 Java");
        String b = createExtractedClaim("熟悉 Redis");
        batchService.review(USER, ClaimBatchReviewService.Action.CONFIRM, List.of(a));

        ClaimBatchReviewService.BatchResult result = batchService.review(
                USER, ClaimBatchReviewService.Action.CONFIRM, List.of(a, b));

        assertThat(result.requested()).isEqualTo(2);
        assertThat(result.succeeded()).isEqualTo(1);
        assertThat(result.failed()).isEqualTo(1);
        ClaimBatchReviewService.Item failed = result.results().stream()
                .filter(item -> !item.success()).findFirst().orElseThrow();
        assertThat(failed.claimId()).isEqualTo(a);
        assertThat(failed.errorCode()).isEqualTo(ApiErrorCode.CLAIM_STATE_CONFLICT.code());
        assertThat(claims.findByClaimIdAndUserId(b, USER).orElseThrow().verificationStatus())
                .isEqualTo(ClaimVerificationStatus.VERIFIED);
    }

    @Test
    @DisplayName("重复请求防护：同一请求内重复 claimId 去重，不产生重复确认记录")
    void duplicateIdsDeduplicated() {
        String a = createExtractedClaim("熟悉 Java");

        ClaimBatchReviewService.BatchResult result = batchService.review(
                USER, ClaimBatchReviewService.Action.CONFIRM, List.of(a, a, a));

        assertThat(result.requested()).isEqualTo(1);
        assertThat(result.succeeded()).isEqualTo(1);
        assertThat(result.results()).hasSize(1);
    }

    @Test
    @DisplayName("已拒绝的 Claim 不被批量复活：确认动作得到 40906 失败项")
    void rejectedClaimNotRevived() {
        String a = createExtractedClaim("熟悉 Java");
        batchService.review(USER, ClaimBatchReviewService.Action.REJECT, List.of(a));

        ClaimBatchReviewService.BatchResult result = batchService.review(
                USER, ClaimBatchReviewService.Action.CONFIRM, List.of(a));

        assertThat(result.results().get(0).success()).isFalse();
        assertThat(result.results().get(0).errorCode())
                .isEqualTo(ApiErrorCode.CLAIM_STATE_CONFLICT.code());
        assertThat(claims.findByClaimIdAndUserId(a, USER).orElseThrow().verificationStatus())
                .isEqualTo(ClaimVerificationStatus.REJECTED);
    }

    @Test
    @DisplayName("过期版本防护：用户已创建新版本后，旧版本不能被批量确认覆盖")
    void staleVersionNotConfirmed() {
        String v1 = createExtractedClaim("熟悉 Java");
        claimService.modify(USER, v1, "熟悉 Java 与 Spring Boot");

        ClaimBatchReviewService.BatchResult result = batchService.review(
                USER, ClaimBatchReviewService.Action.CONFIRM, List.of(v1));

        assertThat(result.results().get(0).success()).isFalse();
        assertThat(result.results().get(0).message()).isEqualTo("superseded_by_new_version");
        assertThat(claims.findByClaimIdAndUserId(v1, USER).orElseThrow().verificationStatus())
                .isEqualTo(ClaimVerificationStatus.NEEDS_REVIEW);
    }

    @Test
    @DisplayName("跨用户 Claim 不可操作：40407 失败项，他人数据不受影响")
    void crossUserClaimNotOperable() {
        String mine = claimService.submitStatement(
                OTHER, new ClaimService.SubmitStatement(ClaimType.SKILL, "他人的事实")).claimId();

        ClaimBatchReviewService.BatchResult result = batchService.review(
                USER, ClaimBatchReviewService.Action.CONFIRM, List.of(mine));

        assertThat(result.results().get(0).success()).isFalse();
        assertThat(result.results().get(0).errorCode())
                .isEqualTo(ApiErrorCode.CLAIM_NOT_FOUND.code());
        assertThat(claims.findByClaimIdAndUserId(mine, OTHER).orElseThrow()
                .verificationStatus()).isEqualTo(ClaimVerificationStatus.NEEDS_REVIEW);
    }

    @Test
    @DisplayName("pending_identity：批量确认得到 42204 失败项（整族排除语义不变）")
    void pendingIdentityHandled() {
        String a = createUserStatement("掌握 Go 语言");
        Claim family = claims.findByClaimIdAndUserId(a, USER).orElseThrow();
        ClaimBatchReviewService pendingBatch = new ClaimBatchReviewService(
                new ClaimService(claims, evidence, new InMemoryClaimAuditLog(),
                        new ConfiguredClaimFamilyIdentityRegistry(
                                List.of(family.claimFamilyId())),
                        Clock.fixed(NOW, ZoneOffset.UTC)));

        ClaimBatchReviewService.BatchResult result =
                pendingBatch.review(USER, ClaimBatchReviewService.Action.CONFIRM, List.of(a));

        assertThat(result.results().get(0).success()).isFalse();
        assertThat(result.results().get(0).errorCode())
                .isEqualTo(ApiErrorCode.CLAIM_IDENTITY_PENDING.code());
    }

    @Test
    @DisplayName("空列表与超上限：400 40001")
    void invalidBatchRejected() {
        assertThatThrownBy(() -> batchService.review(
                        USER, ClaimBatchReviewService.Action.CONFIRM, List.of()))
                .isInstanceOf(BusinessException.class)
                .satisfies(ex -> assertThat(((BusinessException) ex).errorCode())
                        .isEqualTo(ApiErrorCode.INVALID_ARGUMENT));
        assertThatThrownBy(() -> batchService.review(
                        USER, ClaimBatchReviewService.Action.CONFIRM,
                        java.util.stream.IntStream.rangeClosed(1, 51)
                                .mapToObj(i -> "c_dummy_" + i).toList()))
                .isInstanceOf(BusinessException.class)
                .satisfies(ex -> assertThat(((BusinessException) ex).errorCode())
                        .isEqualTo(ApiErrorCode.INVALID_ARGUMENT));
    }
}
