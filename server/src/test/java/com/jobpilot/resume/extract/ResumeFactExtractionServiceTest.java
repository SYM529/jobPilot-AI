package com.jobpilot.resume.extract;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import com.jobpilot.claim.audit.InMemoryClaimAuditLog;
import com.jobpilot.claim.domain.Claim;
import com.jobpilot.claim.service.ClaimService;
import com.jobpilot.claim.service.ConfiguredClaimFamilyIdentityRegistry;
import com.jobpilot.claim.repository.InMemoryClaimEvidenceRepository;
import com.jobpilot.claim.repository.InMemoryClaimRepository;
import com.jobpilot.common.api.ApiErrorCode;
import com.jobpilot.common.exception.BusinessException;
import com.jobpilot.resume.domain.ResumeSource;
import com.jobpilot.resume.domain.ResumeVersion;
import com.jobpilot.resume.repository.InMemoryResumeVersionRepository;

/**
 * 抽取编排服务测试（E.5-C）。
 *
 * <p>覆盖：正常候选抽取、失败如实落任务、并发重复提交保护、重试计数规则、
 * 校验拒绝不入库、失败不留半成品、用户与版本隔离、模型未配置（not_configured）。
 */
class ResumeFactExtractionServiceTest {

    private static final long USER = 7L;

    private static final long OTHER = 8L;

    private static final long RESUME_ID = 55L;

    private static final Instant NOW = Instant.parse("2026-11-27T12:00:00Z");

    private static final String RESUME_TEXT = "专业技能：\n熟悉 Java 与 Spring Boot\n";

    private InMemoryResumeVersionRepository versions;

    private InMemoryClaimRepository claims;

    private InMemoryClaimEvidenceRepository evidence;

    private ExtractionTaskRegistry registry;

    private StubFactExtractor extractor;

    private ResumeFactExtractionService service;

    /** 可编程替身：按预设返回结果（不发出真实网络调用）。 */
    static class StubFactExtractor implements ResumeFactExtractor {
        ExtractionOutcome next;

        @Override
        public ExtractionOutcome extract(long userId, String resumeText) {
            return next;
        }
    }

    @BeforeEach
    void setUp() {
        versions = new InMemoryResumeVersionRepository();
        claims = new InMemoryClaimRepository();
        claims.setFixedCreatedAt(NOW);
        evidence = new InMemoryClaimEvidenceRepository();
        evidence.setFixedCreatedAt(NOW);
        registry = new ExtractionTaskRegistry(Clock.fixed(NOW, ZoneOffset.UTC));
        extractor = new StubFactExtractor();
        service = new ResumeFactExtractionService(versions, extractor, registry, claimService());
    }

    private ClaimService claimService() {
        return new ClaimService(claims, evidence, new InMemoryClaimAuditLog(),
                new ConfiguredClaimFamilyIdentityRegistry(List.of()),
                Clock.fixed(NOW, ZoneOffset.UTC));
    }

    private ResumeVersion createVersion(long userId, long resumeId) {
        return versions.create(userId, resumeId, 1, RESUME_TEXT, ResumeSource.PARSE);
    }

    private static ResumeFactExtractor.FactCandidate validCandidate() {
        return candidateFor(RESUME_TEXT);
    }

    /** 按给定文本构造一条逐字一致的候选（偏移在文本内计算，段落序号 1-based）。 */
    private static ResumeFactExtractor.FactCandidate candidateFor(String text) {
        int start = text.indexOf("熟悉 Java 与 Spring Boot");
        String evidence = "熟悉 Java 与 Spring Boot";
        // E.9-R1：段落序号 1-based —— 起始偏移之前的换行符个数 + 1
        int paragraph = 1;
        for (int index = 0; index < start; index++) {
            if (text.charAt(index) == '\n') {
                paragraph++;
            }
        }
        return new ResumeFactExtractor.FactCandidate(
                "skill", evidence, evidence, start, start + evidence.length(),
                paragraph, null, null);
    }

    @Test
    @DisplayName("正常抽取：任务 SUCCEEDED、创建 needs_review 候选事实")
    void successfulExtractionCreatesClaims() {
        ResumeVersion version = createVersion(USER, RESUME_ID);
        extractor.next = new ResumeFactExtractor.ExtractionOutcome(
                null, "rules-resume-1", "NOT_CONFIGURED", false, List.of(validCandidate()));

        FactExtractionTask task = service.start(USER, RESUME_ID, version.id());

        assertThat(task.status()).isEqualTo(FactExtractionTask.Status.SUCCEEDED);
        assertThat(task.summary()).isNotNull();
        assertThat(task.summary().modelStatus()).isEqualTo("NOT_CONFIGURED");
        assertThat(task.summary().realModel()).isFalse();
        assertThat(task.summary().inputTextLength()).isEqualTo(RESUME_TEXT.length());
        assertThat(task.summary().candidateCount()).isEqualTo(1);
        assertThat(task.summary().validCount()).isEqualTo(1);
        assertThat(task.summary().createdCount()).isEqualTo(1);
        assertThat(task.summary().rejected()).isEmpty();
        assertThat(claims.size()).isEqualTo(1);
        assertThat(task.summary().created().get(0).verificationStatus()).isEqualTo("needs_review");
    }

    @Test
    @DisplayName("质量统计：按抽取器版本透明计数，拒绝/跳过/创建分开呈现")
    void qualityStatsAggregatedFromRealRuns() {
        ResumeVersion version = createVersion(USER, RESUME_ID);
        // 第一次：1 候选 → 创建 1
        extractor.next = new ResumeFactExtractor.ExtractionOutcome(
                null, "rules-resume-2", "NOT_CONFIGURED", false, List.of(validCandidate()));
        service.start(USER, RESUME_ID, version.id());
        // 第二次：同内容去重跳过
        service.start(USER, RESUME_ID, version.id());
        // 第三次：失败任务（不计入 byExtractor）
        extractor.next = ResumeFactExtractor.ExtractionOutcome.failure("ai_unavailable");
        service.start(USER, RESUME_ID, version.id());

        ResumeFactExtractionService.QualityStats stats = service.qualityStats(USER);

        assertThat(stats.taskCount()).isEqualTo(3);
        assertThat(stats.succeededCount()).isEqualTo(2);
        assertThat(stats.failedCount()).isEqualTo(1);
        assertThat(stats.byExtractor()).hasSize(1);
        ResumeFactExtractionService.ExtractorStats ruleStats = stats.byExtractor().get(0);
        assertThat(ruleStats.extractorVersion()).isEqualTo("rules-resume-2");
        assertThat(ruleStats.taskCount()).isEqualTo(2);
        assertThat(ruleStats.candidateCount()).isEqualTo(2);
        assertThat(ruleStats.validCount()).isEqualTo(2);
        assertThat(ruleStats.createdCount()).isEqualTo(1); // 第二次为库内去重跳过，不算新建
    }

    @Test
    @DisplayName("抽取器失败（not_configured）：任务如实 FAILED，不产生任何 Claim")
    void notConfiguredFailsHonest() {
        ResumeVersion version = createVersion(USER, RESUME_ID);
        extractor.next = ResumeFactExtractor.ExtractionOutcome.failure("not_configured");

        FactExtractionTask task = service.start(USER, RESUME_ID, version.id());

        assertThat(task.status()).isEqualTo(FactExtractionTask.Status.FAILED);
        assertThat(task.failureReason()).isEqualTo("not_configured");
        assertThat(task.summary()).isNull();
        assertThat(claims.size()).isZero();
        assertThat(evidence.size()).isZero();
    }

    @Test
    @DisplayName("统计漏斗恒等式：候选 = 通过 + 拒绝 + 批次重复；通过 = 创建 + 库内去重")
    void statisticalFunnelIdentitiesHold() {
        ResumeVersion version = createVersion(USER, RESUME_ID);
        // 混合批次：2 条有效（不同类别同文本）+ 1 条无效 + 1 条批次内重复
        ResumeFactExtractor.FactCandidate validSkill = validCandidate();
        ResumeFactExtractor.FactCandidate validExperience = new ResumeFactExtractor.FactCandidate(
                "experience", validSkill.factText(), validSkill.evidenceText(),
                validSkill.startOffset(), validSkill.endOffset(), validSkill.paragraph(),
                null, null);
        ResumeFactExtractor.FactCandidate invalid = new ResumeFactExtractor.FactCandidate(
                "skill", "编造的证据", "编造的证据", 0, 5, 0, null, null);
        extractor.next = new ResumeFactExtractor.ExtractionOutcome(
                null, "rules-resume-2", "NOT_CONFIGURED", false,
                List.of(validSkill, validExperience, invalid, validCandidate()));

        FactExtractionTask first = service.start(USER, RESUME_ID, version.id());
        FactExtractionTask.Summary s1 = first.summary();
        assertThat(first.status()).isEqualTo(FactExtractionTask.Status.SUCCEEDED);
        // 恒等式①：candidateCount = validCount + rejected + batchDuplicateCount
        assertThat(s1.candidateCount())
                .isEqualTo(s1.validCount() + s1.rejected().size() + s1.batchDuplicateCount());
        assertThat(s1.candidateCount()).isEqualTo(4);
        assertThat(s1.validCount()).isEqualTo(2);
        assertThat(s1.rejected()).hasSize(1);
        assertThat(s1.batchDuplicateCount()).isEqualTo(1);
        // 恒等式②：validCount = createdCount + duplicateSkippedCount（首轮库内无重复）
        assertThat(s1.validCount()).isEqualTo(s1.createdCount() + s1.duplicateSkippedCount());
        assertThat(s1.createdCount()).isEqualTo(2);
        assertThat(s1.duplicateSkippedCount()).isZero();

        // 同一批次再次抽取：valid=2，created=0，库内去重=2
        extractor.next = new ResumeFactExtractor.ExtractionOutcome(
                null, "rules-resume-2", "NOT_CONFIGURED", false,
                List.of(validSkill, validExperience, invalid, validCandidate()));
        FactExtractionTask second = service.start(USER, RESUME_ID, version.id());
        FactExtractionTask.Summary s2 = second.summary();
        assertThat(s2.candidateCount())
                .isEqualTo(s2.validCount() + s2.rejected().size() + s2.batchDuplicateCount());
        assertThat(s2.validCount()).isEqualTo(s2.createdCount() + s2.duplicateSkippedCount());
        assertThat(s2.createdCount()).isZero();
        assertThat(s2.duplicateSkippedCount()).isEqualTo(2);
        assertThat(claims.size()).isEqualTo(2); // 去重跳过没有变成新建
    }

    @Test
    @DisplayName("入库失败是任务级：失败任务零落库、无 summary，不得显示整体成功")
    void dbFailureIsTaskLevelNotCandidateLevel() {
        ResumeVersion version = createVersion(USER, RESUME_ID);
        extractor.next = new ResumeFactExtractor.ExtractionOutcome(
                null, "rules-resume-2", "NOT_CONFIGURED", false, List.of(validCandidate()));

        ClaimService failing = new ClaimService(claims, evidence, new InMemoryClaimAuditLog(),
                new ConfiguredClaimFamilyIdentityRegistry(List.of()),
                Clock.fixed(NOW, ZoneOffset.UTC)) {
            @Override
            public List<CreatedFact> submitExtractedCandidates(
                    long userId, List<ExtractedCandidate> commands) {
                throw new IllegalStateException("simulated db failure");
            }
        };
        ResumeFactExtractionService failingService =
                new ResumeFactExtractionService(versions, extractor, registry, failing);
        FactExtractionTask task = failingService.start(USER, RESUME_ID, version.id());

        assertThat(task.status()).isEqualTo(FactExtractionTask.Status.FAILED);
        assertThat(task.summary()).isNull(); // 失败任务没有"部分成功"的摘要
        assertThat(claims.size()).isZero();
        assertThat(service.qualityStats(USER).failedCount()).isEqualTo(1);
    }

    @Test
    @DisplayName("被校验层拒绝的候选不创建 Claim，只进 rejected 明细")
    void rejectedCandidatesNeverBecomeClaims() {
        ResumeVersion version = createVersion(USER, RESUME_ID);
        String fabricated = "编造的证据文本";
        ResumeFactExtractor.FactCandidate bad = new ResumeFactExtractor.FactCandidate(
                "skill", fabricated, fabricated, 0, fabricated.length(), 0, null, null);
        extractor.next = new ResumeFactExtractor.ExtractionOutcome(
                null, "rules-resume-1", "NOT_CONFIGURED", false,
                List.of(validCandidate(), bad));

        FactExtractionTask task = service.start(USER, RESUME_ID, version.id());

        assertThat(task.status()).isEqualTo(FactExtractionTask.Status.SUCCEEDED);
        assertThat(task.summary().createdCount()).isEqualTo(1);
        assertThat(task.summary().rejected()).hasSize(1);
        assertThat(task.summary().rejected().get(0).reason()).isEqualTo("evidence_not_verbatim");
        assertThat(claims.size()).isEqualTo(1);
    }

    @Test
    @DisplayName("重复抽取：事实库已存在同内容候选时跳过，不重复建族")
    void reExtractionSkipsExistingFacts() {
        ResumeVersion version = createVersion(USER, RESUME_ID);
        extractor.next = new ResumeFactExtractor.ExtractionOutcome(
                null, "rules-resume-1", "NOT_CONFIGURED", false, List.of(validCandidate()));

        service.start(USER, RESUME_ID, version.id());
        FactExtractionTask second = service.start(USER, RESUME_ID, version.id());

        assertThat(second.status()).isEqualTo(FactExtractionTask.Status.SUCCEEDED);
        assertThat(second.summary().createdCount()).isZero();
        assertThat(second.summary().duplicateSkippedCount()).isEqualTo(1);
        assertThat(claims.size()).isEqualTo(1);
    }

    @Test
    @DisplayName("防重复提交：已有 RUNNING 任务时再启动 → 409 40907")
    void activeTaskBlocksDuplicateSubmission() {
        ResumeVersion version = createVersion(USER, RESUME_ID);
        // 直接制造一个 RUNNING 任务（模拟另一个并发请求仍在执行）
        registry.createIfAbsent(USER, RESUME_ID, version.id());

        assertThatThrownBy(() -> service.start(USER, RESUME_ID, version.id()))
                .isInstanceOf(BusinessException.class)
                .satisfies(ex -> assertThat(((BusinessException) ex).errorCode())
                        .isEqualTo(ApiErrorCode.EXTRACTION_TASK_CONFLICT));
    }

    @Test
    @DisplayName("重试失败任务：重试成功 retryCount 不增加（只统计失败重试）")
    void retrySuccessDoesNotCount() {
        ResumeVersion version = createVersion(USER, RESUME_ID);
        extractor.next = ResumeFactExtractor.ExtractionOutcome.failure("ai_unavailable");
        FactExtractionTask failed = service.start(USER, RESUME_ID, version.id());
        assertThat(failed.retryCount()).isZero();

        extractor.next = new ResumeFactExtractor.ExtractionOutcome(
                null, "rules-resume-1", "NOT_CONFIGURED", false, List.of(validCandidate()));
        FactExtractionTask retried = service.retry(USER, failed.taskId());

        assertThat(retried.status()).isEqualTo(FactExtractionTask.Status.SUCCEEDED);
        assertThat(retried.retryCount()).isZero();
        assertThat(claims.size()).isEqualTo(1);
    }

    @Test
    @DisplayName("重试失败计数：每次重试失败 +1；超过上限 422 42205")
    void retryFailureCountingAndLimit() {
        ResumeVersion version = createVersion(USER, RESUME_ID);
        extractor.next = ResumeFactExtractor.ExtractionOutcome.failure("ai_unavailable");
        FactExtractionTask failed = service.start(USER, RESUME_ID, version.id());

        extractor.next = ResumeFactExtractor.ExtractionOutcome.failure("ai_unavailable");
        for (int attempt = 1; attempt <= FactExtractionTask.MAX_FAILED_RETRIES; attempt++) {
            FactExtractionTask task = service.retry(USER, failed.taskId());
            assertThat(task.status()).isEqualTo(FactExtractionTask.Status.FAILED);
            assertThat(task.retryCount()).isEqualTo(attempt);
        }
        assertThatThrownBy(() -> service.retry(USER, failed.taskId()))
                .isInstanceOf(BusinessException.class)
                .satisfies(ex -> assertThat(((BusinessException) ex).errorCode())
                        .isEqualTo(ApiErrorCode.EXTRACTION_RETRY_EXHAUSTED));
    }

    @Test
    @DisplayName("成功任务不可重试：409 40907")
    void succeededTaskNotRetryable() {
        ResumeVersion version = createVersion(USER, RESUME_ID);
        extractor.next = new ResumeFactExtractor.ExtractionOutcome(
                null, "rules-resume-1", "NOT_CONFIGURED", false, List.of(validCandidate()));
        FactExtractionTask task = service.start(USER, RESUME_ID, version.id());

        assertThatThrownBy(() -> service.retry(USER, task.taskId()))
                .isInstanceOf(BusinessException.class)
                .satisfies(ex -> assertThat(((BusinessException) ex).errorCode())
                        .isEqualTo(ApiErrorCode.EXTRACTION_TASK_CONFLICT));
    }

    @Test
    @DisplayName("失败不留半成品：入库阶段抛异常时任务失败且零落库")
    void failureLeavesNoPartialClaims() {
        ResumeVersion version = createVersion(USER, RESUME_ID);
        extractor.next = new ResumeFactExtractor.ExtractionOutcome(
                null, "rules-resume-1", "NOT_CONFIGURED", false, List.of(validCandidate()));

        // 用"入库必抛"的 ClaimService 模拟批量写库失败（真实实现由事务回滚兜底）
        ClaimService failing = new ClaimService(claims, evidence, new InMemoryClaimAuditLog(),
                new ConfiguredClaimFamilyIdentityRegistry(List.of()),
                Clock.fixed(NOW, ZoneOffset.UTC)) {
            @Override
            public List<CreatedFact> submitExtractedCandidates(
                    long userId, List<ExtractedCandidate> commands) {
                throw new IllegalStateException("simulated db failure");
            }
        };
        ResumeFactExtractionService failingService =
                new ResumeFactExtractionService(versions, extractor, registry, failing);

        FactExtractionTask task = failingService.start(USER, RESUME_ID, version.id());

        assertThat(task.status()).isEqualTo(FactExtractionTask.Status.FAILED);
        assertThat(task.failureReason()).isEqualTo("internal_error");
        assertThat(claims.size()).isZero();
        assertThat(evidence.size()).isZero();
    }

    @Test
    @DisplayName("版本归属校验：resumeId 不匹配 → 404 40404")
    void versionOwnershipEnforced() {
        ResumeVersion version = createVersion(USER, RESUME_ID);
        assertThatThrownBy(() -> service.start(USER, RESUME_ID + 1, version.id()))
                .isInstanceOf(BusinessException.class)
                .satisfies(ex -> assertThat(((BusinessException) ex).errorCode())
                        .isEqualTo(ApiErrorCode.RESUME_VERSION_NOT_FOUND));
    }

    @Test
    @DisplayName("用户隔离：同版本其他用户无法启动抽取")
    void crossUserStartIsNotFound() {
        ResumeVersion version = createVersion(USER, RESUME_ID);
        assertThatThrownBy(() -> service.start(OTHER, RESUME_ID, version.id()))
                .isInstanceOf(BusinessException.class)
                .satisfies(ex -> assertThat(((BusinessException) ex).errorCode())
                        .isEqualTo(ApiErrorCode.RESUME_VERSION_NOT_FOUND));
    }

    @Test
    @DisplayName("同一用户不同简历版本互相独立（不串版本）")
    void versionsAreIndependent() {
        ResumeVersion v1 = versions.create(USER, RESUME_ID, 1, "第一版内容", ResumeSource.PARSE);
        ResumeVersion v2 = versions.create(
                USER, RESUME_ID, 2, "第二版：熟悉 Java 与 Spring Boot", ResumeSource.USER_EDIT);
        // 同一条按 v2 文本计算的候选：应用到 v1 时偏移越界被拒，应用到 v2 时逐字成立
        extractor.next = new ResumeFactExtractor.ExtractionOutcome(
                null, "rules-resume-1", "NOT_CONFIGURED", false,
                List.of(candidateFor(v2.content())));

        FactExtractionTask taskV1 = service.start(USER, RESUME_ID, v1.id());
        FactExtractionTask taskV2 = service.start(USER, RESUME_ID, v2.id());

        assertThat(taskV1.summary().createdCount()).isZero();
        assertThat(taskV1.summary().rejected()).hasSize(1);
        assertThat(taskV2.summary().createdCount()).isEqualTo(1);
    }

    @Test
    @DisplayName("任务可追溯：任务历史按版本可查（新→旧）")
    void tasksAreTraceable() {
        ResumeVersion version = createVersion(USER, RESUME_ID);
        extractor.next = ResumeFactExtractor.ExtractionOutcome.failure("ai_unavailable");
        FactExtractionTask first = service.start(USER, RESUME_ID, version.id());

        List<FactExtractionTask> history = service.listTasks(USER, version.id());
        assertThat(history).hasSize(1);
        assertThat(history.get(0).taskId()).isEqualTo(first.taskId());
        assertThat(service.latestTask(USER, version.id())).isPresent();
    }
}
