package com.jobpilot.match.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.time.Instant;
import java.util.List;
import java.util.Optional;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.dao.DataAccessResourceFailureException;

import tools.jackson.databind.json.JsonMapper;

import com.jobpilot.claim.audit.InMemoryClaimAuditLog;
import com.jobpilot.claim.domain.Claim;
import com.jobpilot.claim.domain.ClaimEvidence;
import com.jobpilot.claim.domain.ClaimIds;
import com.jobpilot.claim.domain.ClaimLocator;
import com.jobpilot.claim.domain.ClaimSourceType;
import com.jobpilot.claim.domain.ClaimType;
import com.jobpilot.claim.domain.ClaimVerificationStatus;
import com.jobpilot.claim.domain.EvidenceType;
import com.jobpilot.claim.repository.InMemoryClaimEvidenceRepository;
import com.jobpilot.claim.repository.InMemoryClaimRepository;
import com.jobpilot.claim.service.ClaimService;
import com.jobpilot.claim.service.ConfiguredClaimFamilyIdentityRegistry;
import com.jobpilot.common.api.ApiErrorCode;
import com.jobpilot.common.exception.BusinessException;
import com.jobpilot.job.domain.Job;
import com.jobpilot.job.domain.JobLifecycleStatus;
import com.jobpilot.job.repository.InMemoryJobRepository;
import com.jobpilot.job.repository.JobRepository;
import com.jobpilot.match.api.MatchViews;
import com.jobpilot.match.domain.MatchVerdict;
import com.jobpilot.match.domain.MatchWeights;
import com.jobpilot.match.domain.RequirementCategory;
import com.jobpilot.match.domain.RequirementLevel;
import com.jobpilot.match.engine.MatchingEngine;
import com.jobpilot.match.fact.ClaimBackedEvidenceSource;
import com.jobpilot.match.parse.StubRequirementExtractor;
import com.jobpilot.match.repository.InMemoryJobMatchRepository;
import com.jobpilot.resume.domain.Resume;
import com.jobpilot.resume.domain.ResumeFileType;
import com.jobpilot.resume.domain.ResumeParseStatus;
import com.jobpilot.resume.domain.ResumeSource;
import com.jobpilot.resume.domain.ResumeVersion;
import com.jobpilot.resume.repository.ResumeRepository;
import com.jobpilot.resume.repository.ResumeVersionRepository;

/**
 * 岗位匹配消费 Claim 事实的<b>服务级</b>测试（E.10-A）。
 *
 * <p><b>为什么是服务级</b>：只看 {@code ClaimBackedEvidenceSource} 单测无法证明
 * "匹配服务真实消费了正确的事实"——过滤、来源标签、错误语义、落库形状都在这一层汇合。
 * 本类装配真实的 {@code ClaimService} + {@code ClaimBackedEvidenceSource} +
 * {@code MatchService}，只把外部依赖（简历/版本、职位、匹配结果、要求提取器）换成内存实现。
 *
 * <p>覆盖：最新版本、身份待定、user_statement 跨岗位参与与其无锚点、旧版本不重复消费、
 * 非 verified 排除、跨用户隔离、认证上下文决定 userId、查询失败 vs 确无事实、
 * 无事实不伪造 0 分、来源标签不得写成 resume_text。
 */
@ExtendWith(OutputCaptureExtension.class)
class MatchClaimFactsIntegrationTest {

    private static final long USER = 7L;

    private static final long OTHER = 8L;

    private static final long RESUME_ID = 1L;

    private static final long VERSION_ID = 11L;

    private static final Instant NOW = Instant.parse("2026-11-29T12:00:00Z");

    private static final String CONTENT = "张三\n6 年 Java 后端开发经验，熟悉 Spring Boot";

    private static final String JD = """
            任职要求：
            1. 熟悉 Spring Boot
            """;

    private InMemoryClaimRepository claims;

    private InMemoryClaimEvidenceRepository evidence;

    private final InMemoryJobRepository jobs = new InMemoryJobRepository();

    private final InMemoryJobMatchRepository matches = new InMemoryJobMatchRepository();

    private ResumeRepository resumes;

    private ResumeVersionRepository versions;

    private ClaimService claimService;

    private ClaimBackedEvidenceSource source;

    private Job job;

    private MatchService service;

    @BeforeEach
    void setUp() {
        claims = new InMemoryClaimRepository();
        claims.setFixedCreatedAt(NOW);
        evidence = new InMemoryClaimEvidenceRepository();
        evidence.setFixedCreatedAt(NOW);
        claimService = new ClaimService(claims, evidence, new InMemoryClaimAuditLog(),
                new ConfiguredClaimFamilyIdentityRegistry(List.of()), java.time.Clock.systemUTC());

        resumes = mock(ResumeRepository.class);
        versions = mock(ResumeVersionRepository.class);
        when(resumes.findByIdAndUserId(RESUME_ID, USER)).thenReturn(Optional.of(new Resume(
                RESUME_ID, USER, "简历", "users/7/a.pdf", ResumeFileType.PDF, "a".repeat(64),
                ResumeParseStatus.SUCCEEDED, VERSION_ID, NOW, null)));
        when(versions.findByIdAndResumeAndUser(VERSION_ID, RESUME_ID, USER))
                .thenReturn(Optional.of(new ResumeVersion(
                        VERSION_ID, USER, RESUME_ID, 1, CONTENT, ResumeSource.PARSE,
                        "b".repeat(64), NOW)));

        source = new ClaimBackedEvidenceSource(resumes, versions, claimService);
        job = newJob("后端工程师");
        service = serviceWith(source);
    }

    // ------------------------------------------------------------------
    // 1 / 5：最新版本
    // ------------------------------------------------------------------

    @Test
    @DisplayName("1+5 同族多版本：只消费最新版本，旧版本不重复进入证据")
    void onlyLatestVersionIsConsumed() {
        seedResumeExcerptClaim("cf_exp", "c_exp_v1", 1, ClaimVerificationStatus.VERIFIED, "ev_v1");
        seedResumeExcerptClaim("cf_exp", "c_exp_v2", 2, ClaimVerificationStatus.VERIFIED, "ev_v2");

        MatchViews.Detail detail = create();

        List<MatchViews.Evidence> excerpts = allEvidence(detail);
        assertThat(excerpts).hasSize(1);
        assertThat(excerpts.get(0).claimId()).isEqualTo("c_exp_v2");
        assertThat(excerpts.get(0).claimVersionNo()).isEqualTo(2);
        assertThat(excerpts).noneMatch(item -> "c_exp_v1".equals(item.claimId()));
    }

    @Test
    @DisplayName("最新版本未验证时整族缺席，不回退消费旧版本")
    void latestUnverifiedDoesNotFallBackToOld() {
        seedResumeExcerptClaim("cf_exp", "c_exp_v1", 1, ClaimVerificationStatus.VERIFIED, "ev_v1");
        seedResumeExcerptClaim("cf_exp", "c_exp_v2", 2, ClaimVerificationStatus.NEEDS_REVIEW, "ev_v2");

        MatchViews.Detail detail = create();

        assertThat(allEvidence(detail)).isEmpty();
        assertThat(detail.report().overallVerdict()).isEqualTo(MatchVerdict.INSUFFICIENT_EVIDENCE.dbValue());
    }

    // ------------------------------------------------------------------
    // 2：身份待定
    // ------------------------------------------------------------------

    @Test
    @DisplayName("2 pending_identity 事实族不进入匹配输入（即使 verified）")
    void pendingIdentityExcluded() {
        seedResumeExcerptClaim("cf_pend", "c_pend_v1", 1, ClaimVerificationStatus.VERIFIED, "ev_p1");

        ClaimService guarded = new ClaimService(claims, evidence, new InMemoryClaimAuditLog(),
                new ConfiguredClaimFamilyIdentityRegistry(List.of("cf_pend")),
                java.time.Clock.systemUTC());
        service = serviceWith(new ClaimBackedEvidenceSource(resumes, versions, guarded));

        MatchViews.Detail detail = create();

        assertThat(allEvidence(detail)).isEmpty();
        assertThat(detail.report().summary().totalRequirements()).isEqualTo(1);
        assertThat(detail.report().summary().evaluatedRequirements()).isZero();
    }

    // ------------------------------------------------------------------
    // 3 / 4：user_statement
    // ------------------------------------------------------------------

    @Test
    @DisplayName("3 verified user_statement 参与不同岗位的匹配（通用事实画像）")
    void confirmedStatementParticipatesInEveryJob() {
        confirmStatement("熟悉 Spring Boot 与性能调优");
        Job secondJob = newJob("另一家公司的后端岗位");

        MatchViews.Detail first = create(job.id());
        MatchViews.Detail second = create(secondJob.id());

        assertThat(allEvidence(first))
                .anyMatch(item -> "熟悉 Spring Boot 与性能调优".equals(item.text()));
        assertThat(allEvidence(second))
                .anyMatch(item -> "熟悉 Spring Boot 与性能调优".equals(item.text()));
    }

    @Test
    @DisplayName("4 user_statement 不要求简历锚点，也不伪装成简历解析事实")
    void statementHasNoResumeAnchorAndKeepsSourceType() {
        confirmStatement("熟悉 Spring Boot 与性能调优");

        MatchViews.Detail detail = create();

        MatchViews.Evidence statement = allEvidence(detail).stream()
                .filter(item -> item.text().contains("性能调优"))
                .findFirst()
                .orElseThrow();
        assertThat(statement.startOffset()).isNull();
        assertThat(statement.endOffset()).isNull();
        assertThat(statement.origin()).isEqualTo("claim_evidence");
        assertThat(statement.claimSourceType()).isEqualTo("user_provided");
        assertThat(statement.claimVersionNo()).isEqualTo(1);
        assertThat(statement.claimId()).isNotBlank();
    }

    // ------------------------------------------------------------------
    // 6 / 7：非 verified
    // ------------------------------------------------------------------

    @Test
    @DisplayName("6 已驳回（REJECTED）事实不得作为可信事实（模型无 CONFLICTING 状态，冲突在 verdict 层表达）")
    void rejectedClaimExcluded() {
        seedResumeExcerptClaim("cf_rej", "c_rej_v1", 1, ClaimVerificationStatus.REJECTED, "ev_rej");

        MatchViews.Detail detail = create();

        assertThat(allEvidence(detail)).isEmpty();
        assertThat(detail.report().coverage()).isZero();
    }

    @Test
    @DisplayName("7 未验证（NEEDS_REVIEW）事实不得作为可信事实")
    void unverifiedClaimExcluded() {
        seedResumeExcerptClaim("cf_new", "c_new_v1", 1, ClaimVerificationStatus.NEEDS_REVIEW, "ev_new");

        MatchViews.Detail detail = create();

        assertThat(allEvidence(detail)).isEmpty();
        assertThat(detail.report().overallVerdict())
                .isEqualTo(MatchVerdict.INSUFFICIENT_EVIDENCE.dbValue());
    }

    // ------------------------------------------------------------------
    // 8 / 9：多租户
    // ------------------------------------------------------------------

    @Test
    @DisplayName("8 其他用户的 Claim 不进入当前用户匹配输入")
    void otherUserClaimsExcluded() {
        // 同一简历版本 ID 下，给 OTHER 用户写一条已确认事实
        seedClaim(OTHER, "cf_other", "c_other_v1", 1, ClaimVerificationStatus.VERIFIED,
                "ev_other", CONTENT.substring(3, 23), new ClaimLocator(1, 2, 3, 23));

        MatchViews.Detail detail = create();

        assertThat(allEvidence(detail)).isEmpty();
    }

    @Test
    @DisplayName("9 客户端传入的 jobId/resumeId 只是资源标识：换一个身份调用只得到 40405，且不落库")
    void userIdComesFromCallerContextNotFromPayload() {
        int before = matches.size();

        // 同一条命令，用另一个身份执行：职位归属校验先失败（40405），
        // 说明可见性由认证身份决定，请求体里的 id 不能扩大权限。
        assertThatThrownBy(() -> service.create(OTHER, new MatchService.CreateCommand(
                RESUME_ID, VERSION_ID, job.id())))
                .isInstanceOf(BusinessException.class)
                .satisfies(ex -> assertThat(((BusinessException) ex).errorCode())
                        .isEqualTo(ApiErrorCode.JOB_NOT_FOUND));
        assertThat(matches.size()).isEqualTo(before);
    }

    // ------------------------------------------------------------------
    // 10 / 11：失败语义与"无事实"
    // ------------------------------------------------------------------

    @Test
    @DisplayName("10 DataAccessException（数据库故障）→ 503 依赖不可用（与「确无事实」不同路径），且不落库")
    void factsQueryFailureMapsToDependencyUnavailable() {
        ClaimService failing = mock(ClaimService.class);
        when(failing.factsForResumeVersion(anyLong(), anyLong()))
                .thenThrow(new DataAccessResourceFailureException("claim repository unavailable"));
        MatchService broken = serviceWith(new ClaimBackedEvidenceSource(resumes, versions, failing));

        assertThatThrownBy(() -> broken.create(USER, new MatchService.CreateCommand(
                RESUME_ID, VERSION_ID, job.id())))
                .isInstanceOf(BusinessException.class)
                .satisfies(ex -> assertThat(((BusinessException) ex).errorCode())
                        .isEqualTo(ApiErrorCode.DEPENDENCY_UNAVAILABLE));
        assertThat(matches.size()).isZero();
    }

    @Test
    @DisplayName("10a IllegalArgumentException（程序缺陷）→ 原样传播，不是 50301")
    void illegalArgumentPropagatesUnchecked() {
        ClaimService failing = mock(ClaimService.class);
        when(failing.factsForResumeVersion(anyLong(), anyLong()))
                .thenThrow(new IllegalArgumentException("userId must be positive"));
        MatchService broken = serviceWith(new ClaimBackedEvidenceSource(resumes, versions, failing));

        assertThatThrownBy(() -> broken.create(USER, new MatchService.CreateCommand(
                RESUME_ID, VERSION_ID, job.id())))
                .isInstanceOf(IllegalArgumentException.class)
                .isNotInstanceOf(BusinessException.class)
                .hasMessageContaining("must be positive");
        assertThat(matches.size()).isZero();
    }

    @Test
    @DisplayName("10b NullPointerException（程序缺陷）→ 原样传播，不是 50301")
    void nullPointerPropagatesUnchecked() {
        ClaimService failing = mock(ClaimService.class);
        when(failing.factsForResumeVersion(anyLong(), anyLong()))
                .thenThrow(new NullPointerException("identity registry contract violation"));
        MatchService broken = serviceWith(new ClaimBackedEvidenceSource(resumes, versions, failing));

        assertThatThrownBy(() -> broken.create(USER, new MatchService.CreateCommand(
                RESUME_ID, VERSION_ID, job.id())))
                .isInstanceOf(NullPointerException.class)
                .isNotInstanceOf(BusinessException.class);
        assertThat(matches.size()).isZero();
    }

    @Test
    @DisplayName("10c BusinessException（业务异常）→ 原样传播，错误码不被吞成 50301")
    void businessExceptionPropagatesWithOwnCode() {
        ClaimService failing = mock(ClaimService.class);
        when(failing.factsForResumeVersion(anyLong(), anyLong()))
                .thenThrow(new BusinessException(ApiErrorCode.INVALID_ARGUMENT, "业务校验失败"));
        MatchService broken = serviceWith(new ClaimBackedEvidenceSource(resumes, versions, failing));

        assertThatThrownBy(() -> broken.create(USER, new MatchService.CreateCommand(
                RESUME_ID, VERSION_ID, job.id())))
                .isInstanceOf(BusinessException.class)
                .satisfies(ex -> assertThat(((BusinessException) ex).errorCode())
                        .isEqualTo(ApiErrorCode.INVALID_ARGUMENT));
        assertThat(matches.size()).isZero();
    }

    @Test
    @DisplayName("10d 依赖故障日志：warn + 完整堆栈可排查，且不泄露简历正文/事实内容")
    void dependencyFailureLogContainsStackTraceWithoutSensitiveData(CapturedOutput output) {
        ClaimService failing = mock(ClaimService.class);
        when(failing.factsForResumeVersion(anyLong(), anyLong()))
                .thenThrow(new DataAccessResourceFailureException("claim repository unavailable"));
        MatchService broken = serviceWith(new ClaimBackedEvidenceSource(resumes, versions, failing));

        assertThatThrownBy(() -> broken.create(USER, new MatchService.CreateCommand(
                RESUME_ID, VERSION_ID, job.id()))).isInstanceOf(BusinessException.class);

        String log = output.toString();
        assertThat(log).contains("facts_query_failed");
        assertThat(log).contains("DataAccessResourceFailureException");
        assertThat(log).as("堆栈必须可排查（含项目帧）").contains("at com.jobpilot");
        assertThat(log).as("不得泄露简历正文").doesNotContain("6 年 Java 后端开发经验");
        assertThat(log).as("不得泄露事实文本").doesNotContain("熟悉 Spring Boot");
        assertThat(log).as("不得泄露凭据").doesNotContain("Bearer");
    }

    @Test
    @DisplayName("11 无可用可信事实：不伪造 0 分，scoreTotal 为 null、结论为 insufficient_evidence")
    void noAdmissibleFactsYieldsNoFabricatedZeroScore() {
        seedResumeExcerptClaim("cf_new", "c_new_v1", 1, ClaimVerificationStatus.NEEDS_REVIEW, "ev_new");

        MatchViews.Detail detail = create();

        assertThat(detail.report().scoreTotal()).isNull();
        assertThat(detail.report().overallVerdict())
                .isEqualTo(MatchVerdict.INSUFFICIENT_EVIDENCE.dbValue());
        // 落库行同样不能把"无法计算"写成 0
        assertThat(matches.findByIdAndUserId(detail.id(), USER).orElseThrow().scoreTotal()).isNull();
    }

    // ------------------------------------------------------------------
    // E.10-A：来源标签
    // ------------------------------------------------------------------

    @Test
    @DisplayName("来源标签：claims 模式报告写 claims（修复前被硬编码成 resume_text）")
    void claimModeIsLabelledAsClaims() {
        seedResumeExcerptClaim("cf_exp", "c_exp_v2", 2, ClaimVerificationStatus.VERIFIED, "ev_v2");

        MatchViews.Detail detail = create();

        assertThat(detail.report().evidenceSource()).isEqualTo("claims");
    }

    @Test
    @DisplayName("来源标签：简历原文模式仍写 resume_text（不因本次修改而漂移）")
    void textModeKeepsResumeTextLabel() {
        com.jobpilot.match.fact.InMemoryResumeEvidenceSource textSource =
                new com.jobpilot.match.fact.InMemoryResumeEvidenceSource();
        textSource.seed(USER, RESUME_ID, VERSION_ID, 1, CONTENT);
        MatchService textMode = serviceWith(textSource);

        MatchViews.Detail detail = textMode.create(USER, new MatchService.CreateCommand(
                RESUME_ID, VERSION_ID, job.id()));

        assertThat(detail.report().evidenceSource()).isEqualTo("resume_text");
        assertThat(allEvidence(detail)).isNotEmpty();
    }

    // ------------------------------------------------------------------
    // 辅助
    // ------------------------------------------------------------------

    private MatchService serviceWith(com.jobpilot.match.fact.ResumeEvidenceSource evidenceSource) {
        MatchWeights weights = MatchWeights.mvpDefault();
        StubRequirementExtractor extractor = new StubRequirementExtractor(List.of(
                new StubRequirementExtractor.Spec("熟悉 Spring Boot",
                        RequirementCategory.SKILL, RequirementLevel.REQUIRED,
                        List.of("spring boot"), null, null)));
        return new MatchService(jobs, evidenceSource, extractor, matches,
                new MatchingEngine(weights), new MatchReportCodec(JsonMapper.builder().build()),
                weights);
    }

    private Job newJob(String title) {
        return jobs.insert(new JobRepository.NewJob(
                USER, "manual", null, "dedupe-" + System.nanoTime(),
                title, "某公司", "某公司", "重庆", null, JD, "b".repeat(64),
                JobLifecycleStatus.ACTIVE, null));
    }

    private MatchViews.Detail create() {
        return create(job.id());
    }

    private MatchViews.Detail create(long jobId) {
        return service.create(USER, new MatchService.CreateCommand(RESUME_ID, VERSION_ID, jobId));
    }

    private static List<MatchViews.Evidence> allEvidence(MatchViews.Detail detail) {
        return detail.report().requirements().stream()
                .flatMap(item -> item.evidence().stream())
                .toList();
    }

    private void confirmStatement(String text) {
        Claim created = claimService.submitStatement(USER,
                new ClaimService.SubmitStatement(ClaimType.SKILL, text));
        claimService.confirm(USER, created.claimId());
    }

    private void seedResumeExcerptClaim(
            String familyId, String claimId, int versionNo,
            ClaimVerificationStatus status, String evidenceId) {
        String text = "熟悉 Spring Boot";
        int start = CONTENT.indexOf(text);
        seedClaim(USER, familyId, claimId, versionNo, status, evidenceId,
                text, new ClaimLocator(1, 2, start, start + text.length()));
    }

    private void seedClaim(
            long userId, String familyId, String claimId, int versionNo,
            ClaimVerificationStatus status, String evidenceId,
            String evidenceText, ClaimLocator locator) {
        String claimText = "熟悉 Spring Boot";
        Long supersedesId = versionNo > 1 ? (long) versionNo - 1 : null;
        Claim claim = claims.seed(new Claim(versionNo, userId, familyId, claimId, versionNo,
                ClaimType.SKILL, claimText, ClaimIds.sha256Hex(claimText),
                ClaimSourceType.RESUME_PARSED, status, null, supersedesId, NOW, NOW, null));
        evidence.seed(new ClaimEvidence(1, userId, claim.claimId(), claim.claimFamilyId(),
                VERSION_ID, evidenceId, EvidenceType.RESUME_EXCERPT, evidenceText, locator,
                null, null, null, null, null, null, null, NOW, null));
    }
}
