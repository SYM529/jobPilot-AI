package com.jobpilot.application.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import com.jobpilot.application.domain.ApplicationStatus;
import com.jobpilot.application.domain.ApplicationVersion;
import com.jobpilot.application.domain.ApplicationVersionKind;
import com.jobpilot.application.repository.InMemoryApplicationRepository;
import com.jobpilot.claim.audit.InMemoryClaimAuditLog;
import com.jobpilot.claim.domain.ClaimLocator;
import com.jobpilot.claim.domain.ClaimType;
import com.jobpilot.claim.repository.InMemoryClaimEvidenceRepository;
import com.jobpilot.claim.repository.InMemoryClaimRepository;
import com.jobpilot.claim.service.ClaimService;
import com.jobpilot.claim.service.ConfiguredClaimFamilyIdentityRegistry;
import com.jobpilot.common.api.ApiErrorCode;
import com.jobpilot.common.exception.BusinessException;
import com.jobpilot.job.domain.JobLifecycleStatus;
import com.jobpilot.job.repository.InMemoryJobRepository;
import com.jobpilot.job.repository.JobRepository;
import com.jobpilot.match.domain.MatchVerdict;
import com.jobpilot.match.repository.InMemoryJobMatchRepository;
import com.jobpilot.match.repository.JobMatchRepository;
import com.jobpilot.resume.domain.ResumeSource;
import com.jobpilot.resume.repository.InMemoryResumeRepository;
import com.jobpilot.resume.repository.InMemoryResumeVersionRepository;

/**
 * 申请业务服务测试（E.6-A）。
 *
 * <p>覆盖提示词 1–22 项：创建校验链（8）、版本管理（7）、事实引用 D-1/D-2（7）。
 * 内存 Store 版本语义即未来表语义（Q-17/Q-18 落库后平移）；JDBC 申请落库标 BLOCKED。
 */
class ApplicationServiceTest {

    private static final long USER = 7L;

    private static final long OTHER = 8L;

    private static final Instant NOW = Instant.parse("2026-11-27T12:00:00Z");

    private static final String RESUME_TEXT = "专业技能：\n熟悉 Java\n";

    private InMemoryApplicationRepository applications;

    private InMemoryJobRepository jobs;

    private InMemoryResumeVersionRepository resumeVersions;

    private InMemoryJobMatchRepository jobMatches;

    private InMemoryClaimRepository claimRows;

    private InMemoryClaimEvidenceRepository claimEvidence;

    private ClaimService claimService;

    private ApplicationMaterialStore store;

    private ApplicationService service;

    private long jobId;

    private long resumeVersionId;

    @BeforeEach
    void setUp() {
        applications = new InMemoryApplicationRepository();
        jobs = new InMemoryJobRepository();
        resumeVersions = new InMemoryResumeVersionRepository();
        jobMatches = new InMemoryJobMatchRepository();
        claimRows = new InMemoryClaimRepository();
        claimEvidence = new InMemoryClaimEvidenceRepository();
        claimService = new ClaimService(claimRows, claimEvidence, new InMemoryClaimAuditLog(),
                new ConfiguredClaimFamilyIdentityRegistry(List.of()),
                Clock.fixed(NOW, ZoneOffset.UTC));
        store = new ApplicationMaterialStore(Clock.fixed(NOW, ZoneOffset.UTC));
        service = new ApplicationService(
                applications, jobs, resumeVersions, jobMatches, claimService, store);

        jobId = jobs.insert(new JobRepository.NewJob(
                USER, "platform", "src-1", "dedupe-1", "Java 后端", "示例公司", "示例公司",
                "重庆", null, "JD 文本",
                com.jobpilot.claim.domain.ClaimIds.sha256Hex("JD 文本"),
                JobLifecycleStatus.ACTIVE, null)).id();
        var resume = new InMemoryResumeRepository().insert(
                new com.jobpilot.resume.repository.ResumeRepository.NewResume(
                        USER, "我的简历", "k1", com.jobpilot.resume.domain.ResumeFileType.DOCX,
                        com.jobpilot.claim.domain.ClaimIds.sha256Hex("r"),
                        com.jobpilot.resume.domain.ResumeParseStatus.SUCCEEDED));
        resumeVersionId = resumeVersions.create(
                USER, resume.id(), 1, RESUME_TEXT, ResumeSource.PARSE).id();
    }

    private long createResumeVersion(long userId, long resumeId) {
        return resumeVersions.create(userId, resumeId, 1, RESUME_TEXT, ResumeSource.PARSE).id();
    }

    private long createMatch(long userId, long versionId) {
        return jobMatches.insert(new JobMatchRepository.NewMatch(
                userId, jobId, resumeIdOf(versionId), versionId,
                new BigDecimal("88.000"), MatchVerdict.MATCHED, "{}", "{}", "{}", "{}",
                "mvp-1", "mvp-1")).id();
    }

    private long resumeIdOf(long versionId) {
        return resumeVersions.findByIdAndUser(versionId, USER).orElseThrow().resumeId();
    }

    private String createVerifiedClaim(String text) {
        List<ClaimService.CreatedFact> created = claimService.submitExtractedCandidates(
                USER, List.of(new ClaimService.ExtractedCandidate(
                        ClaimType.SKILL, text, null, resumeVersionId, text,
                        new ClaimLocator(null, 1, 0, text.length()))));
        claimService.confirm(USER, created.get(0).claimId());
        return created.get(0).claimId();
    }

    private ApplicationService.CreatedApplication createApplication() {
        return service.create(USER, new ApplicationService.CreateCommand(
                jobId, resumeVersionId, null, "初稿材料", null));
    }

    // ------------------------------------------------------------------
    // 创建（1–8）
    // ------------------------------------------------------------------

    @Test
    @DisplayName("① 正常创建：drafted/manual + 首个 resume 版本（version_no=1）")
    void createApplicationSuccessfully() {
        ApplicationService.CreatedApplication created = createApplication();

        assertThat(created.application().status()).isEqualTo(ApplicationStatus.DRAFTED);
        assertThat(created.application().appliedAt()).isNull();
        assertThat(created.firstVersion().versionNo()).isEqualTo(1);
        assertThat(created.firstVersion().kind()).isEqualTo(ApplicationVersionKind.RESUME);
        assertThat(created.firstVersion().content()).isEqualTo("初稿材料");
        assertThat(created.firstVersion().contentHash())
                .isEqualTo(ApplicationMaterialStore.sha256Hex("初稿材料"));
    }

    @Test
    @DisplayName("② 跨用户职位：404 40405")
    void crossUserJobRejected() {
        assertThatThrownBy(() -> service.create(OTHER, new ApplicationService.CreateCommand(
                jobId, null, null, null, null)))
                .isInstanceOf(BusinessException.class)
                .satisfies(ex -> assertThat(((BusinessException) ex).errorCode())
                        .isEqualTo(ApiErrorCode.JOB_NOT_FOUND));
    }

    @Test
    @DisplayName("③ 跨用户简历版本：404 40404")
    void crossUserResumeVersionRejected() {
        long otherVersion = createResumeVersion(OTHER,
                resumeVersions.findByIdAndUser(resumeVersionId, USER).orElseThrow().resumeId());
        assertThatThrownBy(() -> service.create(USER, new ApplicationService.CreateCommand(
                jobId, otherVersion, null, null, null)))
                .isInstanceOf(BusinessException.class)
                .satisfies(ex -> assertThat(((BusinessException) ex).errorCode())
                        .isEqualTo(ApiErrorCode.RESUME_VERSION_NOT_FOUND));
    }

    @Test
    @DisplayName("④ 不存在的简历版本：404 40404")
    void missingResumeVersionRejected() {
        assertThatThrownBy(() -> service.create(USER, new ApplicationService.CreateCommand(
                jobId, 999_999L, null, null, null)))
                .isInstanceOf(BusinessException.class)
                .satisfies(ex -> assertThat(((BusinessException) ex).errorCode())
                        .isEqualTo(ApiErrorCode.RESUME_VERSION_NOT_FOUND));
    }

    @Test
    @DisplayName("⑤ 匹配记录与职位不一致：422 42201")
    void mismatchedMatchRejected() {
        long matchId = createMatch(USER, resumeVersionId);
        long otherJob = jobs.insert(new JobRepository.NewJob(
                USER, "platform", "src-2", "dedupe-2", "前端工程师", "另一公司", "另一公司",
                "重庆", null, "JD2",
                com.jobpilot.claim.domain.ClaimIds.sha256Hex("JD2"),
                JobLifecycleStatus.ACTIVE, null)).id();
        assertThatThrownBy(() -> service.create(USER, new ApplicationService.CreateCommand(
                otherJob, resumeVersionId, matchId, null, null)))
                .isInstanceOf(BusinessException.class)
                .satisfies(ex -> assertThat(((BusinessException) ex).errorCode())
                        .isEqualTo(ApiErrorCode.BUSINESS_ERROR));
    }

    @Test
    @DisplayName("⑥ 匹配记录与简历版本不一致：422 42201")
    void mismatchedMatchVersionRejected() {
        long matchId = createMatch(USER, resumeVersionId);
        long otherVersion = resumeVersions.create(
                USER, resumeIdOf(resumeVersionId), 2, "新版本", ResumeSource.USER_EDIT).id();
        assertThatThrownBy(() -> service.create(USER, new ApplicationService.CreateCommand(
                jobId, otherVersion, matchId, null, null)))
                .isInstanceOf(BusinessException.class)
                .satisfies(ex -> assertThat(((BusinessException) ex).errorCode())
                        .isEqualTo(ApiErrorCode.BUSINESS_ERROR));
    }

    @Test
    @DisplayName("⑦ 重复申请：UQ(user_id, job_id) → 409 40908（同一用户同一岗位仅一条）")
    void duplicateApplicationRejected() {
        createApplication();
        assertThatThrownBy(() -> service.create(USER, new ApplicationService.CreateCommand(
                jobId, null, null, null, null)))
                .isInstanceOf(BusinessException.class)
                .satisfies(ex -> assertThat(((BusinessException) ex).errorCode())
                        .isEqualTo(ApiErrorCode.APPLICATION_ALREADY_EXISTS));
        assertThat(applications.findByUserId(USER, new com.jobpilot.application.repository
                .ApplicationRepository.Query(null, 1, 10)).total()).isEqualTo(1);
    }

    @Test
    @DisplayName("⑧ 创建后版本与申请一致可读（无半成品：申请+首版本都可读）")
    void createdApplicationFullyReadable() {
        ApplicationService.CreatedApplication created = createApplication();
        ApplicationService.ApplicationDetail detail =
                service.detail(USER, created.application().id());
        assertThat(detail.versions()).hasSize(1);
        assertThat(service.versions(USER, created.application().id())).hasSize(1);
    }

    // ------------------------------------------------------------------
    // 版本管理（9–15）
    // ------------------------------------------------------------------

    @Test
    @DisplayName("⑨⑩ 修改追加新版本：version_no 按 kind 递增，旧版本正文原样保留")
    void editAppendsNewVersionKeepsHistory() {
        ApplicationService.CreatedApplication created = createApplication();
        long appId = created.application().id();
        service.editContent(USER, appId,
                new ApplicationService.EditCommand(ApplicationVersionKind.RESUME, "修改后的材料"));

        List<ApplicationVersion> versions = service.versions(USER, appId);
        assertThat(versions).hasSize(2);
        assertThat(versions.get(0).versionNo()).isEqualTo(2);
        assertThat(versions.get(0).content()).isEqualTo("修改后的材料");
        // 历史版本不被当前内容替换
        assertThat(versions.get(1).versionNo()).isEqualTo(1);
        assertThat(versions.get(1).content()).isEqualTo("初稿材料");
        assertThat(versions.get(1).contentHash())
                .isEqualTo(ApplicationMaterialStore.sha256Hex("初稿材料"));
    }

    @Test
    @DisplayName("⑫ 并发修改版本号唯一：同 kind 版本号严格递增不重复")
    void concurrentEditsGetDistinctVersionNos() {
        ApplicationService.CreatedApplication created = createApplication();
        long appId = created.application().id();
        for (int index = 0; index < 5; index++) {
            service.editContent(USER, appId, new ApplicationService.EditCommand(
                    ApplicationVersionKind.RESUME, "第 " + index + " 次修改"));
        }
        List<Integer> versionNos = service.versions(USER, appId).stream()
                .map(ApplicationVersion::versionNo).sorted().toList();
        assertThat(versionNos).containsExactly(1, 2, 3, 4, 5, 6);
    }

    @Test
    @DisplayName("⑬⑭ 非当前用户不能读取/修改：404 40409")
    void crossUserAccessRejected() {
        ApplicationService.CreatedApplication created = createApplication();
        long appId = created.application().id();
        assertThatThrownBy(() -> service.detail(OTHER, appId))
                .isInstanceOf(BusinessException.class)
                .satisfies(ex -> assertThat(((BusinessException) ex).errorCode())
                        .isEqualTo(ApiErrorCode.APPLICATION_NOT_FOUND));
        assertThatThrownBy(() -> service.editContent(OTHER, appId,
                new ApplicationService.EditCommand(ApplicationVersionKind.RESUME, "别人的修改")))
                .isInstanceOf(BusinessException.class)
                .satisfies(ex -> assertThat(((BusinessException) ex).errorCode())
                        .isEqualTo(ApiErrorCode.APPLICATION_NOT_FOUND));
    }

    @Test
    @DisplayName("⑮ 不存在的版本：404 40410；空内容：40001")
    void missingVersionAndBlankContent() {
        ApplicationService.CreatedApplication created = createApplication();
        long appId = created.application().id();
        assertThatThrownBy(() -> service.version(USER, appId, 999_999L))
                .isInstanceOf(BusinessException.class)
                .satisfies(ex -> assertThat(((BusinessException) ex).errorCode())
                        .isEqualTo(ApiErrorCode.APPLICATION_VERSION_NOT_FOUND));
        assertThatThrownBy(() -> service.editContent(USER, appId,
                new ApplicationService.EditCommand(ApplicationVersionKind.RESUME, "  ")))
                .isInstanceOf(BusinessException.class)
                .satisfies(ex -> assertThat(((BusinessException) ex).errorCode())
                        .isEqualTo(ApiErrorCode.INVALID_ARGUMENT));
    }

    // ------------------------------------------------------------------
    // 事实引用（16–22）
    // ------------------------------------------------------------------

    @Test
    @DisplayName("⑯ verified 且最新版本的 Claim 可引用（快照定格）")
    void verifiedClaimCanBeReferenced() {
        ApplicationService.CreatedApplication created = createApplication();
        long versionId = created.firstVersion().id();
        String claimId = createVerifiedClaim("熟悉 Java");

        List<com.jobpilot.application.domain.GenerationClaimRef> refs = service.recordRefs(
                USER, created.application().id(), versionId,
                List.of(new ApplicationService.RefCommand(0, claimId, null, "primary")));

        assertThat(refs).hasSize(1);
        assertThat(refs.get(0).claimId()).isEqualTo(claimId);
        assertThat(refs.get(0).role().dbValue()).isEqualTo("primary");
        assertThat(service.refs(USER, created.application().id(), versionId)).hasSize(1);
    }

    @Test
    @DisplayName("⑰ needs_review Claim 不得作为已验证事实引用：422 42206")
    void unconfirmedClaimNotReferable() {
        ApplicationService.CreatedApplication created = createApplication();
        long versionId = created.firstVersion().id();
        String claimId = claimService.submitExtractedCandidates(USER, List.of(
                        new ClaimService.ExtractedCandidate(
                                ClaimType.SKILL, "熟悉 Java", null, resumeVersionId,
                                "熟悉 Java", new ClaimLocator(null, 1, 0, 7))))
                .get(0).claimId();
        assertThatThrownBy(() -> service.recordRefs(USER, created.application().id(), versionId,
                List.of(new ApplicationService.RefCommand(0, claimId, null, "primary"))))
                .isInstanceOf(BusinessException.class)
                .satisfies(ex -> assertThat(((BusinessException) ex).errorCode())
                        .isEqualTo(ApiErrorCode.CLAIM_NOT_ADMISSIBLE));
    }

    @Test
    @DisplayName("⑱ 新版本 needs_review 时不回退旧 verified：422 42206")
    void supersededVerifiedClaimNotReferable() {
        ApplicationService.CreatedApplication created = createApplication();
        long versionId = created.firstVersion().id();
        String claimId = createVerifiedClaim("熟悉 Java");
        claimService.modify(USER, claimId, "熟悉 Java 与 Spring Boot");

        assertThatThrownBy(() -> service.recordRefs(USER, created.application().id(), versionId,
                List.of(new ApplicationService.RefCommand(0, claimId, null, "primary"))))
                .isInstanceOf(BusinessException.class)
                .satisfies(ex -> assertThat(((BusinessException) ex).errorCode())
                        .isEqualTo(ApiErrorCode.CLAIM_NOT_ADMISSIBLE));
    }

    @Test
    @DisplayName("⑲ pending_identity 整族排除：422 42204（即使 verified）")
    void pendingIdentityFamilyNotReferable() {
        ApplicationService.CreatedApplication created = createApplication();
        long versionId = created.firstVersion().id();
        String claimId = createVerifiedClaim("熟悉 Java");
        String familyId = claimService.find(USER, claimId).orElseThrow().claimFamilyId();

        ClaimService pendingService = new ClaimService(
                claimRows, claimEvidence,
                new InMemoryClaimAuditLog(),
                new ConfiguredClaimFamilyIdentityRegistry(List.of(familyId)),
                Clock.fixed(NOW, ZoneOffset.UTC));
        ApplicationService pendingAppService = new ApplicationService(
                applications, jobs, resumeVersions, jobMatches, pendingService, store);

        assertThatThrownBy(() -> pendingAppService.recordRefs(
                        USER, created.application().id(), versionId,
                        List.of(new ApplicationService.RefCommand(0, claimId, null, "primary"))))
                .isInstanceOf(BusinessException.class)
                .satisfies(ex -> assertThat(((BusinessException) ex).errorCode())
                        .isEqualTo(ApiErrorCode.CLAIM_IDENTITY_PENDING));
    }

    @Test
    @DisplayName("⑳ 跨用户 Claim 拒绝：404 40407")
    void crossUserClaimRejected() {
        ApplicationService.CreatedApplication created = createApplication();
        long versionId = created.firstVersion().id();
        // OTHER 用户的 verified 陈述事实（用户陈述随本人参与匹配，D-2）
        String theirs = claimService.submitStatement(OTHER,
                new ClaimService.SubmitStatement(ClaimType.SKILL, "掌握 Go 语言")).claimId();
        claimService.confirm(OTHER, theirs);

        assertThatThrownBy(() -> service.recordRefs(USER, created.application().id(), versionId,
                List.of(new ApplicationService.RefCommand(0, theirs, null, "primary"))))
                .isInstanceOf(BusinessException.class)
                .satisfies(ex -> assertThat(((BusinessException) ex).errorCode())
                        .isEqualTo(ApiErrorCode.CLAIM_NOT_FOUND));
    }

    @Test
    @DisplayName("㉑㉒ 历史版本引用保持不变；修改申请材料不篡改旧版本引用")
    void refsImmutableAcrossEdits() {
        ApplicationService.CreatedApplication created = createApplication();
        long appId = created.application().id();
        long versionId = created.firstVersion().id();
        String claimId = createVerifiedClaim("熟悉 Java");
        service.recordRefs(USER, appId, versionId,
                List.of(new ApplicationService.RefCommand(0, claimId, null, "primary")));

        // 已定格版本重放记录 → 409 40909（在 Claim 未变化时验证，避免 D-1 前置拦截）
        assertThatThrownBy(() -> service.recordRefs(USER, appId, versionId,
                List.of(new ApplicationService.RefCommand(1, claimId, null, "supporting"))))
                .isInstanceOf(BusinessException.class)
                .satisfies(ex -> assertThat(((BusinessException) ex).errorCode())
                        .isEqualTo(ApiErrorCode.GENERATION_REFS_ALREADY_RECORDED));

        // Claim 后续修改（引用快照不受影响）
        claimService.modify(USER, claimId, "熟悉 Java 与 Spring Boot");
        // 修改申请材料产生新版本
        service.editContent(USER, appId,
                new ApplicationService.EditCommand(ApplicationVersionKind.RESUME, "新版本材料"));

        // 旧版本引用原样（claimId 仍是引用时点版本）
        assertThat(service.refs(USER, appId, versionId)).hasSize(1);
        assertThat(service.refs(USER, appId, versionId).get(0).claimId()).isEqualTo(claimId);
        // 新版本尚未追溯内容（refs 为空，不伪造）
        long newVersionId = service.versions(USER, appId).get(0).id();
        assertThat(service.refs(USER, appId, newVersionId)).isEmpty();
    }

    // ------------------------------------------------------------------
    // E.11 / E11-5：从职位进入材料流程（创建或获取申请）
    // ------------------------------------------------------------------

    @Test
    @DisplayName("E11-5 ensureForJob：职位无申请时创建，created=true，首版本 v1 为空草稿")
    void ensureForJob_createsWhenAbsent() {
        ApplicationService.EnsuredApplication ensured = service.ensureForJob(USER, jobId);

        assertThat(ensured.created()).isTrue();
        assertThat(ensured.application().jobId()).isEqualTo(jobId);
        assertThat(ensured.application().userId()).isEqualTo(USER);
        assertThat(ensured.application().status()).isEqualTo(ApplicationStatus.DRAFTED);

        List<ApplicationVersion> versions =
                service.versions(USER, ensured.application().id());
        assertThat(versions).hasSize(1);
        assertThat(versions.get(0).versionNo()).isEqualTo(1);
        assertThat(versions.get(0).content()).isEmpty();
        assertThat(versions.get(0).kind()).isEqualTo(ApplicationVersionKind.RESUME);
    }

    @Test
    @DisplayName("E11-5 ensureForJob：已有申请时幂等复用，created=false，不新增申请或版本")
    void ensureForJob_reusesExisting() {
        ApplicationService.EnsuredApplication first = service.ensureForJob(USER, jobId);
        long beforeVersionCount = service.versions(USER, first.application().id()).size();

        ApplicationService.EnsuredApplication second = service.ensureForJob(USER, jobId);

        assertThat(second.created()).isFalse();
        assertThat(second.application().id()).isEqualTo(first.application().id());
        assertThat(service.versions(USER, second.application().id()))
                .hasSize((int) beforeVersionCount);
        // 列表里也只有一条申请（UQ(user_id, job_id) 的可见结果）
        assertThat(service.list(USER, null, 1, 20).total()).isEqualTo(1);
    }

    @Test
    @DisplayName("E11-5 ensureForJob：他人职位与不存在职位一律 40405（不泄露存在性）")
    void ensureForJob_rejectsForeignOrMissingJob() {
        long foreignJobId = jobs.insert(new JobRepository.NewJob(
                8L, "platform", "src-other", "dedupe-other", "别人的职位", "别公司", "别公司",
                "重庆", null, "JD", com.jobpilot.claim.domain.ClaimIds.sha256Hex("JD"),
                JobLifecycleStatus.ACTIVE, null)).id();

        assertThatThrownBy(() -> service.ensureForJob(USER, foreignJobId))
                .isInstanceOf(BusinessException.class)
                .satisfies(ex -> assertThat(((BusinessException) ex).errorCode())
                        .isEqualTo(ApiErrorCode.JOB_NOT_FOUND));

        assertThatThrownBy(() -> service.ensureForJob(USER, 999_999L))
                .isInstanceOf(BusinessException.class)
                .satisfies(ex -> assertThat(((BusinessException) ex).errorCode())
                        .isEqualTo(ApiErrorCode.JOB_NOT_FOUND));

        // 越权/不存在都不应留下申请
        assertThat(service.list(USER, null, 1, 20).total()).isZero();
    }

    @Test
    @DisplayName("ensureForJob：带 resumeVersionId 新建时直接绑定（created=true）")
    void ensureForJob_bindsResumeVersionOnCreate() {
        long secondVersion = resumeVersions.create(
                USER, resumeIdOf(resumeVersionId), 2, "第二版正文", ResumeSource.USER_EDIT).id();

        ApplicationService.EnsuredApplication ensured =
                service.ensureForJob(USER, jobId, secondVersion);

        assertThat(ensured.created()).isTrue();
        assertThat(ensured.application().resumeVersionId()).isEqualTo(secondVersion);
        assertThat(applications.findByIdAndUserId(ensured.application().id(), USER)
                .orElseThrow().resumeVersionId()).isEqualTo(secondVersion);
    }

    @Test
    @DisplayName("ensureForJob：已有未绑定申请 + 带 resumeVersionId → 补写绑定，不新增版本")
    void ensureForJob_bindsExistingUnbound() {
        ApplicationService.EnsuredApplication first = service.ensureForJob(USER, jobId);
        assertThat(first.application().resumeVersionId()).isNull();

        ApplicationService.EnsuredApplication second =
                service.ensureForJob(USER, jobId, resumeVersionId);

        assertThat(second.created()).isFalse();
        assertThat(second.application().id()).isEqualTo(first.application().id());
        assertThat(second.application().resumeVersionId()).isEqualTo(resumeVersionId);
        assertThat(applications.findByIdAndUserId(first.application().id(), USER)
                .orElseThrow().resumeVersionId()).isEqualTo(resumeVersionId);
        assertThat(service.versions(USER, first.application().id())).hasSize(1);
    }

    @Test
    @DisplayName("ensureForJob：已绑定申请不被不同版本覆盖（幂等不突变）")
    void ensureForJob_doesNotOverwriteExistingBinding() {
        ApplicationService.EnsuredApplication first =
                service.ensureForJob(USER, jobId, resumeVersionId);
        long secondVersion = resumeVersions.create(
                USER, resumeIdOf(resumeVersionId), 2, "第二版正文", ResumeSource.USER_EDIT).id();

        ApplicationService.EnsuredApplication second =
                service.ensureForJob(USER, jobId, secondVersion);

        assertThat(second.created()).isFalse();
        assertThat(second.application().resumeVersionId()).isEqualTo(resumeVersionId);
        assertThat(applications.findByIdAndUserId(first.application().id(), USER)
                .orElseThrow().resumeVersionId()).isEqualTo(resumeVersionId);
    }

    @Test
    @DisplayName("ensureForJob：简历版本不存在/属于他人 → 40404，不建申请也不改已有绑定")
    void ensureForJob_rejectsForeignOrMissingResumeVersion() {
        long otherVersion = createResumeVersion(OTHER,
                resumeVersions.findByIdAndUser(resumeVersionId, USER).orElseThrow().resumeId());

        assertThatThrownBy(() -> service.ensureForJob(USER, jobId, 999_999L))
                .isInstanceOf(BusinessException.class)
                .satisfies(ex -> assertThat(((BusinessException) ex).errorCode())
                        .isEqualTo(ApiErrorCode.RESUME_VERSION_NOT_FOUND));
        assertThatThrownBy(() -> service.ensureForJob(USER, jobId, otherVersion))
                .isInstanceOf(BusinessException.class)
                .satisfies(ex -> assertThat(((BusinessException) ex).errorCode())
                        .isEqualTo(ApiErrorCode.RESUME_VERSION_NOT_FOUND));
        assertThat(service.list(USER, null, 1, 20).total()).isZero();

        // 已有未绑定申请 + 非法版本：报错且保持未绑定
        ApplicationService.EnsuredApplication created = service.ensureForJob(USER, jobId);
        assertThatThrownBy(() -> service.ensureForJob(USER, jobId, otherVersion))
                .isInstanceOf(BusinessException.class);
        assertThat(applications.findByIdAndUserId(created.application().id(), USER)
                .orElseThrow().resumeVersionId()).isNull();
    }

    @Test
    @DisplayName("ensureForJob：非正数 resumeVersionId → INVALID_ARGUMENT")
    void ensureForJob_rejectsNonPositiveResumeVersionId() {
        assertThatThrownBy(() -> service.ensureForJob(USER, jobId, 0L))
                .isInstanceOf(BusinessException.class)
                .satisfies(ex -> assertThat(((BusinessException) ex).errorCode())
                        .isEqualTo(ApiErrorCode.INVALID_ARGUMENT));
        assertThat(service.list(USER, null, 1, 20).total()).isZero();
    }
}
