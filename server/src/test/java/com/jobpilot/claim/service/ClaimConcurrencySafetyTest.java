package com.jobpilot.claim.service;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import com.jobpilot.claim.audit.InMemoryClaimAuditLog;
import com.jobpilot.claim.domain.Claim;
import com.jobpilot.claim.domain.ClaimIds;
import com.jobpilot.claim.domain.ClaimLocator;
import com.jobpilot.claim.domain.ClaimSourceType;
import com.jobpilot.claim.domain.ClaimType;
import com.jobpilot.claim.domain.ClaimVerificationStatus;
import com.jobpilot.claim.repository.ClaimRepository;
import com.jobpilot.claim.repository.InMemoryClaimEvidenceRepository;
import com.jobpilot.claim.repository.InMemoryClaimRepository;
import com.jobpilot.common.api.ApiErrorCode;
import com.jobpilot.common.exception.BusinessException;

/**
 * 批量审核与状态流转的并发安全测试（E.5-E1）。
 *
 * <p>四个场景，重点验证<b>竞态窗口</b>而非普通过期检查：
 * <ul>
 *   <li>场景 A：旧版本非最新，批量确认拒绝（前置检查）；</li>
 *   <li>场景 B：<b>竞态窗口</b>——检查后、状态写入前新版本落库，确认必须失败
 *       （权威保证在 {@code compareAndSetStatusIfLatestVersion}，用竞态注入替身验证）；</li>
 *   <li>场景 C：并发确认同一版本，最多一个成功；</li>
 *   <li>场景 D：拒绝与新版本创建并发，旧版本不得复活或覆盖性拒绝。</li>
 * </ul>
 *
 * <p>诚实边界：内存替身验证<b>守卫逻辑与失败路径</b>；数据库行锁/当前读下的
 * 真实原子性由 {@code compareAndSetStatusIfLatestVersion} 的单条条件 UPDATE 承担，
 * 其验证标 <b>JDBC BLOCKED</b>（无数据库环境），不伪报通过。
 */
class ClaimConcurrencySafetyTest {

    private static final long USER = 7L;

    private static final Instant NOW = Instant.parse("2026-11-27T12:00:00Z");

    private InMemoryClaimRepository claims;

    private InMemoryClaimEvidenceRepository evidence;

    private ClaimService claimService;

    @BeforeEach
    void setUp() {
        claims = new InMemoryClaimRepository();
        claims.setFixedCreatedAt(NOW);
        evidence = new InMemoryClaimEvidenceRepository();
        evidence.setFixedCreatedAt(NOW);
        claimService = new ClaimService(claims, evidence, new InMemoryClaimAuditLog(),
                new ConfiguredClaimFamilyIdentityRegistry(List.of()),
                Clock.fixed(NOW, ZoneOffset.UTC));
    }

    private String createExtractedClaim(String text) {
        return claimService.submitExtractedCandidates(USER, List.of(
                        new ClaimService.ExtractedCandidate(
                                ClaimType.SKILL, text, null, 101L, text,
                                new ClaimLocator(null, 1, 0, text.length()))))
                .get(0).claimId();
    }

    /** 竞态注入替身：在 CAS 执行的瞬间，"另一个事务"抢先创建新版本。 */
    static class VersionLandsDuringCasRepository extends InMemoryClaimRepository {

        final AtomicBoolean raced = new AtomicBoolean(false);

        @Override
        public synchronized int compareAndSetStatusIfLatestVersion(
                long userId, String claimId,
                ClaimVerificationStatus expected, ClaimVerificationStatus target) {
            if (raced.compareAndSet(false, true)) {
                // 模拟场景 B/D 的竞态窗口：检查已过、写入未发生时新版本落库
                Claim current = findByClaimIdAndUserId(claimId, userId).orElseThrow();
                insert(new ClaimRepository.NewClaim(
                        userId, current.claimFamilyId(),
                        ClaimIds.claimId(current.claimFamilyId(), current.versionNo() + 1),
                        current.versionNo() + 1,
                        current.claimType(),
                        current.claimText() + "（并发创建的新版本）",
                        ClaimIds.sha256Hex(current.claimText() + "（并发创建的新版本）"),
                        ClaimSourceType.USER_PROVIDED,
                        ClaimVerificationStatus.NEEDS_REVIEW,
                        null, current.id()));
            }
            return super.compareAndSetStatusIfLatestVersion(userId, claimId, expected, target);
        }
    }

    // ------------------------------------------------------------------
    // 场景 A：前置检查（快速失败，非并发安全依据）
    // ------------------------------------------------------------------

    @Test
    @DisplayName("场景 A：旧版本不是最新版本，批量确认被拒绝")
    void scenarioA_staleVersionRejectedByBatch() {
        ClaimBatchReviewService batchService = new ClaimBatchReviewService(claimService);
        String v1 = createExtractedClaim("熟悉 Java");
        claimService.modify(USER, v1, "熟悉 Java 与 Spring Boot");

        ClaimBatchReviewService.BatchResult result =
                batchService.review(USER, ClaimBatchReviewService.Action.CONFIRM, List.of(v1));

        assertThat(result.results().get(0).success()).isFalse();
        assertThat(result.results().get(0).message()).isEqualTo("superseded_by_new_version");
        assertThat(claims.findByClaimIdAndUserId(v1, USER).orElseThrow().verificationStatus())
                .isEqualTo(ClaimVerificationStatus.NEEDS_REVIEW);
    }

    // ------------------------------------------------------------------
    // 场景 B：竞态窗口——检查后、写入前新版本落库
    // ------------------------------------------------------------------

    @Test
    @DisplayName("场景 B：竞态窗口内新版本落库——过期版本不得成功确认（守卫在 CAS 层）")
    void scenarioB_raceWindowClosedAtCasLayer() {
        VersionLandsDuringCasRepository racingRepo = new VersionLandsDuringCasRepository();
        ClaimService racingService = new ClaimService(racingRepo, evidence,
                new InMemoryClaimAuditLog(),
                new ConfiguredClaimFamilyIdentityRegistry(List.of()),
                Clock.fixed(NOW, ZoneOffset.UTC));
        // 通过 racingRepo 所在服务链路建事实（同一数据域），随后确认触发竞态注入
        String v1 = racingService.submitExtractedCandidates(USER, List.of(
                        new ClaimService.ExtractedCandidate(
                                ClaimType.SKILL, "熟悉 Java", null, 101L, "熟悉 Java",
                                new ClaimLocator(null, 1, 0, "熟悉 Java".length()))))
                .get(0).claimId();
        // CAS 瞬间"并发事务"创建了 v2
        assertThatThrownByConfirm(racingService, v1);

        // v1 未被确认（仍 needs_review）；v2 原样存在；族内没有 verified
        Claim v1After = racingRepo.findByClaimIdAndUserId(v1, USER).orElseThrow();
        assertThat(v1After.verificationStatus()).isEqualTo(ClaimVerificationStatus.NEEDS_REVIEW);
        Claim v2 = racingRepo.findByFamily(USER, v1After.claimFamilyId()).stream()
                .filter(claim -> claim.versionNo() == 2).findFirst().orElseThrow();
        assertThat(v2.verificationStatus()).isEqualTo(ClaimVerificationStatus.NEEDS_REVIEW);
        assertThat(racingRepo.findByFamily(USER, v1After.claimFamilyId()))
                .noneMatch(claim -> claim.verificationStatus() == ClaimVerificationStatus.VERIFIED);
    }

    @Test
    @DisplayName("场景 B（批量）：竞态窗口同样被 CAS 层封闭，批量得到失败项")
    void scenarioB_raceWindowClosedForBatch() {
        VersionLandsDuringCasRepository racingRepo = new VersionLandsDuringCasRepository();
        ClaimService racingService = new ClaimService(racingRepo, evidence,
                new InMemoryClaimAuditLog(),
                new ConfiguredClaimFamilyIdentityRegistry(List.of()),
                Clock.fixed(NOW, ZoneOffset.UTC));
        ClaimBatchReviewService batchService = new ClaimBatchReviewService(racingService);
        String v1 = racingService.submitExtractedCandidates(USER, List.of(
                        new ClaimService.ExtractedCandidate(
                                ClaimType.SKILL, "熟悉 Java", null, 101L, "熟悉 Java",
                                new ClaimLocator(null, 1, 0, "熟悉 Java".length()))))
                .get(0).claimId();

        ClaimBatchReviewService.BatchResult result =
                batchService.review(USER, ClaimBatchReviewService.Action.CONFIRM, List.of(v1));

        assertThat(result.results().get(0).success()).isFalse();
        assertThat(result.results().get(0).errorCode())
                .isEqualTo(ApiErrorCode.CLAIM_STATE_CONFLICT.code());
        assertThat(racingRepo.findByClaimIdAndUserId(v1, USER).orElseThrow()
                .verificationStatus()).isEqualTo(ClaimVerificationStatus.NEEDS_REVIEW);
    }

    // ------------------------------------------------------------------
    // 场景 C：并发确认同一版本，最多一个成功
    // ------------------------------------------------------------------

    @Test
    @DisplayName("场景 C：两个请求同时确认同一版本——恰好一个成功，另一个 40906")
    void scenarioC_concurrentConfirmAtMostOneSucceeds() throws Exception {
        String claimId = createExtractedClaim("熟悉 Java");
        ExecutorService pool = Executors.newFixedThreadPool(2);
        CountDownLatch start = new CountDownLatch(1);
        Future<Integer> first = pool.submit(() -> confirmAwaiting(claimService, claimId, start));
        Future<Integer> second = pool.submit(() -> confirmAwaiting(claimService, claimId, start));
        start.countDown();
        int succeeded = first.get(10, TimeUnit.SECONDS) + second.get(10, TimeUnit.SECONDS);
        pool.shutdownNow();

        assertThat(succeeded).isEqualTo(1);
        assertThat(claims.findByClaimIdAndUserId(claimId, USER).orElseThrow()
                .verificationStatus()).isEqualTo(ClaimVerificationStatus.VERIFIED);
        // 恰好一条确认审计 + 恰好一条确认证据（用户陈述场景）——无重复确认记录
        // （本事实是 AI 类：证据在抽取时已写入；这里验证状态只翻转一次）
        assertThat(claims.findByClaimIdAndUserId(claimId, USER).orElseThrow().versionNo())
                .isEqualTo(1);
    }

    private int confirmAwaiting(ClaimService service, String claimId, CountDownLatch start) {
        try {
            start.await();
            service.confirm(USER, claimId);
            return 1;
        } catch (BusinessException ex) {
            assertThat(ex.errorCode()).isEqualTo(ApiErrorCode.CLAIM_STATE_CONFLICT);
            return 0;
        } catch (Exception ex) {
            throw new IllegalStateException(ex);
        }
    }

    private static void assertThatThrownByConfirm(ClaimService service, String claimId) {
        try {
            service.confirm(USER, claimId);
            throw new AssertionError("应当拒绝确认（40906）");
        } catch (BusinessException ex) {
            assertThat(ex.errorCode()).isEqualTo(ApiErrorCode.CLAIM_STATE_CONFLICT);
        }
    }

    // ------------------------------------------------------------------
    // 场景 D：拒绝与新版本创建并发
    // ------------------------------------------------------------------

    @Test
    @DisplayName("场景 D：竞态窗口内新版本落库——拒绝失败，旧版本不复活、新版本不被覆盖")
    void scenarioD_rejectRaceWithNewVersion() {
        VersionLandsDuringCasRepository racingRepo = new VersionLandsDuringCasRepository();
        ClaimService racingService = new ClaimService(racingRepo, evidence,
                new InMemoryClaimAuditLog(),
                new ConfiguredClaimFamilyIdentityRegistry(List.of()),
                Clock.fixed(NOW, ZoneOffset.UTC));
        String v1 = racingService.submitExtractedCandidates(USER, List.of(
                        new ClaimService.ExtractedCandidate(
                                ClaimType.SKILL, "熟悉 Redis", null, 102L, "熟悉 Redis",
                                new ClaimLocator(null, 1, 0, "熟悉 Redis".length()))))
                .get(0).claimId();
        try {
            racingService.reject(USER, v1);
            throw new AssertionError("竞态下拒绝应当失败（40906）");
        } catch (BusinessException ex) {
            assertThat(ex.errorCode()).isEqualTo(ApiErrorCode.CLAIM_STATE_CONFLICT);
        }

        Claim v1After = racingRepo.findByClaimIdAndUserId(v1, USER).orElseThrow();
        assertThat(v1After.verificationStatus()).isEqualTo(ClaimVerificationStatus.NEEDS_REVIEW);
        Claim v2 = racingRepo.findByFamily(USER, v1After.claimFamilyId()).stream()
                .filter(claim -> claim.versionNo() == 2).findFirst().orElseThrow();
        assertThat(v2.verificationStatus()).isEqualTo(ClaimVerificationStatus.NEEDS_REVIEW);
        assertThat(v2.claimText()).isEqualTo("熟悉 Redis（并发创建的新版本）");
        // 事实库内容不变：没有产生 verified/rejected 行（旧版本未被复活或覆盖性拒绝）
        assertThat(racingRepo.findByFamily(USER, v1After.claimFamilyId()))
                .noneMatch(claim -> claim.verificationStatus() != ClaimVerificationStatus.NEEDS_REVIEW);
    }

    @Test
    @DisplayName("守卫不破坏正常路径：最新版本确认/拒绝不受影响")
    void guardDoesNotBreakHappyPath() {
        String claimId = createExtractedClaim("熟悉 Java");
        Claim confirmed = claimService.confirm(USER, claimId);
        assertThat(confirmed.verificationStatus()).isEqualTo(ClaimVerificationStatus.VERIFIED);

        String other = createExtractedClaim("熟悉 Redis");
        Claim rejected = claimService.reject(USER, other);
        assertThat(rejected.verificationStatus()).isEqualTo(ClaimVerificationStatus.REJECTED);
    }
}
