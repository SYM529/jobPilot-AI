package com.jobpilot.application.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import com.jobpilot.application.domain.ApplicationVersion;
import com.jobpilot.application.domain.ApplicationStatus;
import com.jobpilot.application.domain.ApplicationVersionCause;
import com.jobpilot.application.domain.ApplicationVersionKind;
import com.jobpilot.application.repository.ApplicationRepository;
import com.jobpilot.application.repository.InMemoryApplicationRepository;
import com.jobpilot.claim.audit.InMemoryClaimAuditLog;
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
import com.jobpilot.match.repository.InMemoryJobMatchRepository;
import com.jobpilot.match.repository.JobMatchRepository;
import com.jobpilot.resume.repository.InMemoryResumeVersionRepository;

/**
 * 申请与内存版本 Store 的一致性/故障注入测试（E.6-A1）。
 *
 * <p>覆盖提示词 1–10：双 Store 失败注入（DB 成功版本失败 / DB 失败零残留 /
 * 提交竞态重复 40908）、并发修改版本号唯一、失败不消耗版本号、跨申请序号独立、
 * 重启后历史丢失如实判定、引用批量失败无部分成功、新版本不继承引用、
 * 历史引用不随 Claim 修改变化。
 */
class ApplicationConsistencyTest {

    private static final long USER = 7L;

    private static final Instant NOW = Instant.parse("2026-11-27T12:00:00Z");

    private InMemoryApplicationRepository applications;

    private InMemoryJobRepository jobs;

    private InMemoryResumeVersionRepository resumeVersions;

    private InMemoryJobMatchRepository jobMatches;

    private ClaimService claimService;

    private ApplicationMaterialStore store;

    private ApplicationService service;

    private long jobId;

    @BeforeEach
    void setUp() {
        applications = new InMemoryApplicationRepository();
        jobs = new InMemoryJobRepository();
        resumeVersions = new InMemoryResumeVersionRepository();
        jobMatches = new InMemoryJobMatchRepository();
        claimService = new ClaimService(new InMemoryClaimRepository(),
                new InMemoryClaimEvidenceRepository(), new InMemoryClaimAuditLog(),
                new ConfiguredClaimFamilyIdentityRegistry(List.of()),
                Clock.fixed(NOW, ZoneOffset.UTC));
        store = new ApplicationMaterialStore(Clock.fixed(NOW, ZoneOffset.UTC));
        service = new ApplicationService(applications, jobs, resumeVersions, jobMatches,
                claimService, store);
        jobId = jobs.insert(new JobRepository.NewJob(
                USER, "platform", "s1", "d1", "Java 后端", "公司", "公司",
                "重庆", null, "JD",
                com.jobpilot.claim.domain.ClaimIds.sha256Hex("JD"),
                JobLifecycleStatus.ACTIVE, null)).id();
    }

    private String createVerifiedStatement(String text) {
        String claimId = claimService.submitStatement(
                USER, new ClaimService.SubmitStatement(ClaimType.SKILL, text)).claimId();
        claimService.confirm(USER, claimId);
        return claimId;
    }

    // ------------------------------------------------------------------
    // 1. DB 成功 + 首版本保存失败 → 补偿 + 异常传播，无"无版本的成功"
    // ------------------------------------------------------------------

    @Test
    @DisplayName("① DB 插入成功、首版本保存失败：申请被补偿移除，异常如实抛出")
    void versionFailureCompensatesDbInsert() {
        ApplicationMaterialStore failingStore = new ApplicationMaterialStore(
                Clock.fixed(NOW, ZoneOffset.UTC)) {
            @Override
            public synchronized ApplicationVersion appendVersion(
                    long userId, long applicationId, ApplicationVersionKind kind,
                    String content, ApplicationVersionCause cause, String generator) {
                throw new IllegalStateException("simulated store failure");
            }
        };
        ApplicationService failingService = new ApplicationService(
                applications, jobs, resumeVersions, jobMatches, claimService, failingStore);

        assertThatThrownBy(() -> failingService.create(USER,
                new ApplicationService.CreateCommand(jobId, null, null, "初稿", null)))
                .isInstanceOf(IllegalStateException.class);

        // 补偿后：数据库中不存在该申请（"只有申请没有版本"的记录不可达）
        assertThat(applications.findByUserId(USER,
                new ApplicationRepository.Query(null, 1, 10)).total()).isZero();
        assertThat(applications.findByUserIdAndJobId(USER, jobId)).isEmpty();
    }

    // ------------------------------------------------------------------
    // 2. DB 插入失败 → 内存零残留
    // ------------------------------------------------------------------

    @Test
    @DisplayName("② DB 插入失败：异常传播且内存版本零残留")
    void dbFailureLeavesNoMemoryResidue() {
        ApplicationRepository failingRepo = new InMemoryApplicationRepository() {
            @Override
            public com.jobpilot.application.domain.Application insert(
                    com.jobpilot.application.repository.ApplicationRepository.NewApplication application) {
                throw new IllegalStateException("simulated db failure");
            }
        };
        ApplicationService failingService = new ApplicationService(
                failingRepo, jobs, resumeVersions, jobMatches, claimService, store);

        assertThatThrownBy(() -> failingService.create(USER,
                new ApplicationService.CreateCommand(jobId, null, null, "初稿", null)))
                .isInstanceOf(IllegalStateException.class);

        // 内存 Store 无任何版本（内存写在 DB 之后，DB 失败即零残留）
        assertThat(store.findVersions(USER, 1L)).isEmpty();
        assertThat(store.findVersions(USER, 2L)).isEmpty();
    }

    // ------------------------------------------------------------------
    // 3. 首版本保存成功，重复请求不产生第二个首版
    // ------------------------------------------------------------------

    @Test
    @DisplayName("③ 重复请求：409 40908 且不产生第二个首版本")
    void duplicateRequestDoesNotDuplicateFirstVersion() {
        service.create(USER, new ApplicationService.CreateCommand(jobId, null, null, "初稿", null));
        int versionsBefore = store.findVersions(USER, 1L).size();

        assertThatThrownBy(() -> service.create(USER,
                new ApplicationService.CreateCommand(jobId, null, null, "初稿", null)))
                .isInstanceOf(BusinessException.class)
                .satisfies(ex -> assertThat(((BusinessException) ex).errorCode())
                        .isEqualTo(ApiErrorCode.APPLICATION_ALREADY_EXISTS));

        assertThat(store.findVersions(USER, 1L)).hasSize(versionsBefore);
    }

    // ------------------------------------------------------------------
    // 3b. 提交竞态：前置检查通过但 insert 撞唯一键 → 40908 且内存零残留
    // ------------------------------------------------------------------

    @Test
    @DisplayName("③b 并发创建竞态：检查通过后插入撞 UQ → 40908、内存零残留")
    void raceBetweenCheckAndInsertLeavesNoMemoryResidue() {
        ApplicationRepository racingRepo = new InMemoryApplicationRepository() {
            @Override
            public Optional<com.jobpilot.application.domain.Application> findByUserIdAndJobId(
                    long userId, long jobId) {
                // 模拟竞态：前置检查时对方尚未提交（返回空）
                return Optional.empty();
            }

            @Override
            public com.jobpilot.application.domain.Application insert(
                    com.jobpilot.application.repository.ApplicationRepository.NewApplication application) {
                // 插入时对方已提交，撞 UQ(user_id, job_id)
                throw new BusinessException(ApiErrorCode.APPLICATION_ALREADY_EXISTS, null);
            }
        };
        ApplicationService racingService = new ApplicationService(
                racingRepo, jobs, resumeVersions, jobMatches, claimService, store);

        assertThatThrownBy(() -> racingService.create(USER,
                new ApplicationService.CreateCommand(jobId, null, null, "初稿", null)))
                .isInstanceOf(BusinessException.class)
                .satisfies(ex -> assertThat(((BusinessException) ex).errorCode())
                        .isEqualTo(ApiErrorCode.APPLICATION_ALREADY_EXISTS));

        assertThat(store.findVersions(USER, 1L)).isEmpty();
        assertThat(store.findVersions(USER, 2L)).isEmpty();
    }

    // ------------------------------------------------------------------
    // 4. 多线程并发修改：版本号唯一且严格递增
    // ------------------------------------------------------------------

    @Test
    @DisplayName("④ 同一 JVM 多线程修改：12 次编辑得到 2..13 且无重复版本号")
    void concurrentEditsProduceUniqueVersionNos() throws Exception {
        ApplicationService.CreatedApplication created = service.create(USER,
                new ApplicationService.CreateCommand(jobId, null, null, "初稿", null));
        long appId = created.application().id();
        ExecutorService pool = Executors.newFixedThreadPool(4);
        CountDownLatch start = new CountDownLatch(1);
        Set<Integer> versionNos = ConcurrentHashMap.newKeySet();
        List<Future<Void>> tasks = new java.util.ArrayList<>();
        for (int thread = 0; thread < 4; thread++) {
            final int t = thread;
            tasks.add(pool.submit(() -> {
                start.await();
                for (int index = 0; index < 3; index++) {
                    ApplicationVersion version = service.editContent(USER, appId,
                            new ApplicationService.EditCommand(
                                    ApplicationVersionKind.RESUME,
                                    "线程" + t + "第" + index + "次修改"));
                    versionNos.add(version.versionNo());
                }
                return null;
            }));
        }
        start.countDown();
        for (Future<Void> task : tasks) {
            task.get(15, TimeUnit.SECONDS);
        }
        pool.shutdownNow();

        assertThat(versionNos).containsExactlyInAnyOrder(2, 3, 4, 5, 6, 7, 8, 9, 10, 11, 12, 13);
    }

    // ------------------------------------------------------------------
    // 5. 修改失败不消耗版本号
    // ------------------------------------------------------------------

    @Test
    @DisplayName("⑤ 修改失败（空白内容）不消耗版本号：下一次成功编辑紧接 v2")
    void failedEditDoesNotConsumeVersionNo() {
        ApplicationService.CreatedApplication created = service.create(USER,
                new ApplicationService.CreateCommand(jobId, null, null, "初稿", null));
        long appId = created.application().id();

        assertThatThrownBy(() -> service.editContent(USER, appId,
                new ApplicationService.EditCommand(ApplicationVersionKind.RESUME, "   ")))
                .isInstanceOf(BusinessException.class);

        ApplicationVersion next = service.editContent(USER, appId,
                new ApplicationService.EditCommand(ApplicationVersionKind.RESUME, "正式修改"));
        assertThat(next.versionNo()).isEqualTo(2); // 不是 3（失败未烧号）
    }

    // ------------------------------------------------------------------
    // 6. 不同申请的版本序号独立
    // ------------------------------------------------------------------

    @Test
    @DisplayName("⑥ 不同申请版本序号独立：各自从 v1 开始，互不串号")
    void versionSequencesAreIndependentPerApplication() {
        long secondJobId = jobs.insert(new JobRepository.NewJob(
                USER, "platform", "s2", "d2", "前端工程师", "公司B", "公司B",
                "重庆", null, "JD2",
                com.jobpilot.claim.domain.ClaimIds.sha256Hex("JD2"),
                JobLifecycleStatus.ACTIVE, null)).id();
        ApplicationService.CreatedApplication first = service.create(USER,
                new ApplicationService.CreateCommand(jobId, null, null, "A 初稿", null));
        ApplicationService.CreatedApplication second = service.create(USER,
                new ApplicationService.CreateCommand(secondJobId, null, null, "B 初稿", null));

        service.editContent(USER, first.application().id(),
                new ApplicationService.EditCommand(ApplicationVersionKind.RESUME, "A v2"));
        service.editContent(USER, second.application().id(),
                new ApplicationService.EditCommand(ApplicationVersionKind.RESUME, "B v2"));
        service.editContent(USER, first.application().id(),
                new ApplicationService.EditCommand(ApplicationVersionKind.RESUME, "A v3"));

        assertThat(store.findVersions(USER, first.application().id()))
                .extracting(ApplicationVersion::versionNo)
                .containsExactly(3, 2, 1);
        assertThat(store.findVersions(USER, second.application().id()))
                .extracting(ApplicationVersion::versionNo)
                .containsExactly(2, 1);
    }

    // ------------------------------------------------------------------
    // 7. 服务重启后历史缺失如实判定
    // ------------------------------------------------------------------

    @Test
    @DisplayName("⑦ 重启模拟：版本清空后详情返回 versionHistoryLostLikely=true，不虚构历史")
    void restartHistoryLossIsReportedFaithfully() {
        ApplicationService.CreatedApplication created = service.create(USER,
                new ApplicationService.CreateCommand(jobId, null, null, "初稿", null));
        long appId = created.application().id();
        assertThat(service.detail(USER, appId).versionHistoryLostLikely()).isFalse();

        // 模拟服务重启（Store 清空；申请记录仍在）
        store.clear();
        ApplicationService.ApplicationDetail detail = service.detail(USER, appId);

        assertThat(detail.versions()).isEmpty(); // 不虚构历史版本
        assertThat(detail.versionHistoryLostLikely()).isTrue();
        // 编辑仍可用（用户可重新生成材料），但处于丢失提示之下
        ApplicationVersion version = service.editContent(USER, appId,
                new ApplicationService.EditCommand(ApplicationVersionKind.RESUME, "重启后的新版本"));
        assertThat(version.versionNo()).isEqualTo(1); // 内存中的第一版，如实呈现
    }

    // ------------------------------------------------------------------
    // 8. 引用批量保存失败：无部分成功
    // ------------------------------------------------------------------

    @Test
    @DisplayName("⑧ 引用批量中一条非法 → 整体失败，无任何引用落库（无部分成功）")
    void refsBatchFailureHasNoPartialWrites() {
        ApplicationService.CreatedApplication created = service.create(USER,
                new ApplicationService.CreateCommand(jobId, null, null, "初稿", null));
        long versionId = created.firstVersion().id();
        String verified = createVerifiedStatement("熟悉 Java");
        String unconfirmed = claimService.submitStatement(
                USER, new ClaimService.SubmitStatement(ClaimType.SKILL, "熟悉 Redis")).claimId();

        assertThatThrownBy(() -> service.recordRefs(USER, created.application().id(), versionId,
                List.of(
                        new ApplicationService.RefCommand(0, verified, null, "primary"),
                        new ApplicationService.RefCommand(1, unconfirmed, null, "supporting"))))
                .isInstanceOf(BusinessException.class)
                .satisfies(ex -> assertThat(((BusinessException) ex).errorCode())
                        .isEqualTo(ApiErrorCode.CLAIM_NOT_ADMISSIBLE));

        // 无部分成功：合法的第一条也没有落库
        assertThat(service.refs(USER, created.application().id(), versionId)).isEmpty();
    }

    // ------------------------------------------------------------------
    // 9/10. 新版本不继承引用；历史引用不随 Claim 修改变化
    // ------------------------------------------------------------------

    @Test
    @DisplayName("⑨⑩ 新版本不继承引用；历史引用不随 Claim 修改变化")
    void refsAreVersionScopedAndImmutable() {
        ApplicationService.CreatedApplication created = service.create(USER,
                new ApplicationService.CreateCommand(jobId, null, null, "初稿", null));
        long appId = created.application().id();
        long versionId = created.firstVersion().id();
        String claimId = createVerifiedStatement("熟悉 Java");
        service.recordRefs(USER, appId, versionId,
                List.of(new ApplicationService.RefCommand(0, claimId, null, "primary")));

        // Claim 修改 + 材料新版本
        claimService.modify(USER, claimId, "熟悉 Java 与 Spring Boot");
        service.editContent(USER, appId,
                new ApplicationService.EditCommand(ApplicationVersionKind.RESUME, "新版材料"));

        // 旧版本引用原样（版本级 claimId，未动态解析成最新内容）
        assertThat(service.refs(USER, appId, versionId).get(0).claimId()).isEqualTo(claimId);
        // 新版本不继承引用（空 = 尚未追溯）
        long newVersionId = service.versions(USER, appId).get(0).id();
        assertThat(newVersionId).isNotEqualTo(versionId);
        assertThat(service.refs(USER, appId, newVersionId)).isEmpty();
    }

    // ------------------------------------------------------------------
    // E.6-A1a：历史丢失信号（启发式）的场景覆盖
    // ------------------------------------------------------------------

    @Test
    @DisplayName("场景 B：重启后旧申请（createdAt 早于本次运行）无内存版本 → lostLikely=true")
    void scenarioB_oldApplicationWithoutVersionsReportedLost() {
        // 直接落一条"历史运行期创建"的申请（createdAt 早于本次 Store 生命周期）
        InMemoryApplicationRepository baseRepo = new InMemoryApplicationRepository();
        com.jobpilot.application.domain.Application legacy =
                baseRepo.insert(new ApplicationRepository.NewApplication(
                        USER, jobId, null, ApplicationStatus.DRAFTED,
                        com.jobpilot.application.domain.ApplicationEnums.Source.MANUAL, null));
        com.jobpilot.application.domain.Application aged = new com.jobpilot.application.domain.Application(
                legacy.id(), legacy.userId(), legacy.jobId(), legacy.resumeVersionId(),
                legacy.status(), legacy.appliedAt(), legacy.source(),
                legacy.completionSource(), legacy.completionNote(), legacy.failureReason(),
                legacy.notes(), NOW.minusSeconds(3600), NOW.minusSeconds(3600), null);
        // InMemory 仓储没有 update 通道：用带 createdAt 覆写的替身仓储验证判定
        InMemoryApplicationRepository agedRepo = new InMemoryApplicationRepository() {
            {
                // 把 base 仓储的行搬进本替身（保持同一 id），再以覆写读取返回 aged 视图
                rowsPutDirect(legacy.id(), legacy);
            }
            @Override
            public Optional<com.jobpilot.application.domain.Application> findByIdAndUserId(
                    long id, long userId) {
                return super.findByIdAndUserId(id, userId)
                        .map(row -> row.id() == legacy.id() ? aged : row);
            }
        };
        ApplicationService agedService = new ApplicationService(
                agedRepo, jobs, resumeVersions, jobMatches, claimService, store);

        ApplicationService.ApplicationDetail detail = agedService.detail(USER, legacy.id());
        assertThat(detail.versions()).isEmpty(); // 不虚构历史
        assertThat(detail.versionHistoryLostLikely()).isTrue();
    }

    @Test
    @DisplayName("场景 D：时间相等/精度/UTC 不影响判定（无版本即 true，与时间比较解耦）")
    void scenarioD_timeEqualityDoesNotBreakSignal() {
        // createdAt（NOW）与 Store 生命周期同一时点：旧实现依赖 isBefore 会误判，
        // 新判定与时间完全解耦——无版本即 lostLikely=true
        InMemoryApplicationRepository baseRepo = new InMemoryApplicationRepository();
        com.jobpilot.application.domain.Application legacy =
                baseRepo.insert(new ApplicationRepository.NewApplication(
                        USER, jobId, null, ApplicationStatus.DRAFTED,
                        com.jobpilot.application.domain.ApplicationEnums.Source.MANUAL, null));
        com.jobpilot.application.domain.Application sameInstant =
                new com.jobpilot.application.domain.Application(
                        legacy.id(), legacy.userId(), legacy.jobId(), legacy.resumeVersionId(),
                        legacy.status(), legacy.appliedAt(), legacy.source(),
                        legacy.completionSource(), legacy.completionNote(),
                        legacy.failureReason(), legacy.notes(), NOW, NOW, null);
        InMemoryApplicationRepository sameRepo = new InMemoryApplicationRepository() {
            {
                rowsPutDirect(legacy.id(), legacy);
            }
            @Override
            public Optional<com.jobpilot.application.domain.Application> findByIdAndUserId(
                    long id, long userId) {
                return super.findByIdAndUserId(id, userId)
                        .map(row -> row.id() == legacy.id() ? sameInstant : row);
            }
        };
        ApplicationService sameService = new ApplicationService(
                sameRepo, jobs, resumeVersions, jobMatches, claimService, store);

        assertThat(sameService.detail(USER, legacy.id()).versionHistoryLostLikely()).isTrue();
    }

    @Test
    @DisplayName("场景 A/E：本次创建且首版本存在 → false（既有断言保持）")
    void scenarioA_and_E_newApplicationWithVersionIsFalse() {
        ApplicationService.CreatedApplication created = service.create(USER,
                new ApplicationService.CreateCommand(jobId, null, null, "初稿", null));
        assertThat(service.detail(USER, created.application().id())
                .versionHistoryLostLikely()).isFalse();
    }

    // ------------------------------------------------------------------
    // E.6-A1a：补偿事务语义——原始失败不被补偿吞掉
    // ------------------------------------------------------------------

    @Test
    @DisplayName("补偿失败：原始异常为主、补偿异常为 suppressed、不返回成功")
    void compensationFailureDoesNotSwallowOriginalFailure() {
        ApplicationRepository compensatingRepo = new InMemoryApplicationRepository() {
            @Override
            public int softDelete(long userId, long id) {
                throw new IllegalStateException("simulated compensation failure");
            }
        };
        ApplicationMaterialStore failingStore = new ApplicationMaterialStore(
                Clock.fixed(NOW, ZoneOffset.UTC)) {
            @Override
            public synchronized ApplicationVersion appendVersion(
                    long userId, long applicationId, ApplicationVersionKind kind,
                    String content, ApplicationVersionCause cause, String generator) {
                throw new IllegalStateException("simulated store failure");
            }
        };
        ApplicationService failingService = new ApplicationService(
                compensatingRepo, jobs, resumeVersions, jobMatches, claimService, failingStore);

        assertThatThrownBy(() -> failingService.create(USER,
                new ApplicationService.CreateCommand(jobId, null, null, "初稿", null)))
                .isInstanceOf(IllegalStateException.class)
                .isNotEqualTo(new IllegalStateException("simulated compensation failure"))
                .satisfies(ex -> {
                    // 原始失败（store 写入异常类型）为主异常
                    assertThat(ex).hasMessage("simulated store failure");
                    // 补偿失败为 suppressed，未被吞掉
                    assertThat(ex.getSuppressed()).anySatisfy(suppressed ->
                            assertThat(suppressed).hasMessage("simulated compensation failure"));
                });

        // 不返回成功：申请未出现在仓储（内存替身场景下 softDelete 未执行成功，
        // 依靠"无版本即不完整"的语义与丢失信号如实呈现）
        assertThat(store.findVersions(USER, 1L)).isEmpty();
    }

    // ------------------------------------------------------------------
    // E.10-C / N-4：内存版本上限——达到 50 后明确拒绝，不静默裁剪
    // ------------------------------------------------------------------

    /** 通过真实服务入口依次追加到上限（create 已产生 v1）。 */
    private void fillToLimit(long userId, long appId) {
        for (int versionNo = 2;
                versionNo <= ApplicationMaterialStore.MAX_VERSIONS_PER_APPLICATION; versionNo++) {
            service.editContent(userId, appId, new ApplicationService.EditCommand(
                    ApplicationVersionKind.RESUME, "第" + versionNo + "版正文"));
        }
    }

    @Test
    @DisplayName("N-4 第 1–50 个版本全部保留；第 51 个明确拒绝 42201，历史既不被删除也不被覆盖")
    void versionCapRejectsFiftyFirstVersionAndKeepsHistory() {
        long appId = service.create(USER,
                new ApplicationService.CreateCommand(jobId, null, null, "初稿", null))
                .application().id();
        fillToLimit(USER, appId);

        // 50 个版本全部在库（含首版本），版本号 1..50 无缺号无重复
        List<ApplicationVersion> full = service.versions(USER, appId);
        assertThat(full).hasSize(ApplicationMaterialStore.MAX_VERSIONS_PER_APPLICATION);
        assertThat(full.stream().map(ApplicationVersion::versionNo).distinct().count())
                .isEqualTo(ApplicationMaterialStore.MAX_VERSIONS_PER_APPLICATION);
        assertThat(full.stream().mapToInt(ApplicationVersion::versionNo).min().orElseThrow())
                .isEqualTo(1);
        assertThat(full.stream().mapToInt(ApplicationVersion::versionNo).max().orElseThrow())
                .isEqualTo(ApplicationMaterialStore.MAX_VERSIONS_PER_APPLICATION);

        // 第 51 个：明确失败（E.10-C / N-8：专用码 42211，不再是泛型 42201）
        assertThatThrownBy(() -> service.editContent(USER, appId,
                new ApplicationService.EditCommand(ApplicationVersionKind.RESUME, "第 51 版正文")))
                .isInstanceOf(BusinessException.class)
                .satisfies(ex -> assertThat(((BusinessException) ex).errorCode())
                        .isEqualTo(ApiErrorCode.APPLICATION_VERSION_LIMIT_REACHED));

        // 失败后仍能读到全部 50 个历史版本（没有静默裁剪）
        List<ApplicationVersion> after = service.versions(USER, appId);
        assertThat(after).hasSize(ApplicationMaterialStore.MAX_VERSIONS_PER_APPLICATION);

        // 首版本与最后一个版本的正文/哈希逐字节不变
        ApplicationVersion first = after.stream()
                .filter(version -> version.versionNo() == 1).findFirst().orElseThrow();
        assertThat(first.content()).isEqualTo("初稿");
        assertThat(first.contentHash()).isEqualTo(ApplicationMaterialStore.sha256Hex("初稿"));
        ApplicationVersion last = after.stream()
                .filter(version -> version.versionNo()
                        == ApplicationMaterialStore.MAX_VERSIONS_PER_APPLICATION)
                .findFirst().orElseThrow();
        assertThat(last.content()).isEqualTo(
                "第" + ApplicationMaterialStore.MAX_VERSIONS_PER_APPLICATION + "版正文");
        assertThat(last.contentHash()).isEqualTo(ApplicationMaterialStore.sha256Hex(
                "第" + ApplicationMaterialStore.MAX_VERSIONS_PER_APPLICATION + "版正文"));

        // 失败不消耗版本号：仍然没有第 51 个版本
        assertThat(after).noneMatch(version -> version.versionNo()
                > ApplicationMaterialStore.MAX_VERSIONS_PER_APPLICATION);
    }

    @Test
    @DisplayName("N-4 上限按 Application 隔离：A 满 50 不阻塞 B，也不阻塞另一个用户")
    void versionCapIsPerApplicationAndPerUser() {
        long saturated = service.create(USER,
                new ApplicationService.CreateCommand(jobId, null, null, "初稿", null))
                .application().id();
        fillToLimit(USER, saturated);
        assertThatThrownBy(() -> service.editContent(USER, saturated,
                new ApplicationService.EditCommand(ApplicationVersionKind.RESUME, "溢出")))
                .isInstanceOf(BusinessException.class);

        // 同一用户的另一个申请（另一个职位），仅有一个首版本 → 仍可继续追加
        long secondJobId = jobs.insert(new JobRepository.NewJob(
                USER, "platform", "s2", "d2", "第二个职位", "公司", "公司",
                "重庆", null, "JD2",
                com.jobpilot.claim.domain.ClaimIds.sha256Hex("JD2"),
                JobLifecycleStatus.ACTIVE, null)).id();
        long secondApp = service.create(USER,
                new ApplicationService.CreateCommand(secondJobId, null, null, "初稿二", null))
                .application().id();
        ApplicationVersion appended = service.editContent(USER, secondApp,
                new ApplicationService.EditCommand(ApplicationVersionKind.RESUME, "第二版"));
        assertThat(appended.versionNo()).isEqualTo(2);

        // 另一个用户自己的申请同样不受影响
        long otherJobId = jobs.insert(new JobRepository.NewJob(
                8L, "platform", "s3", "d3", "他人职位", "公司", "公司",
                "重庆", null, "JD3",
                com.jobpilot.claim.domain.ClaimIds.sha256Hex("JD3"),
                JobLifecycleStatus.ACTIVE, null)).id();
        long otherApp = service.create(8L,
                new ApplicationService.CreateCommand(otherJobId, null, null, "他人初稿", null))
                .application().id();
        ApplicationVersion otherAppended = service.editContent(8L, otherApp,
                new ApplicationService.EditCommand(ApplicationVersionKind.RESUME, "他人第二版"));
        assertThat(otherAppended.versionNo()).isEqualTo(2);
        // 隔离：8 号用户读不到 7 号用户的申请版本（40409，不泄露存在性）
        assertThatThrownBy(() -> service.versions(8L, secondApp))
                .isInstanceOf(BusinessException.class)
                .satisfies(ex -> assertThat(((BusinessException) ex).errorCode())
                        .isEqualTo(ApiErrorCode.APPLICATION_NOT_FOUND));
    }
}
