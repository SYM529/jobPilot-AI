package com.jobpilot.application.service;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import com.jobpilot.application.domain.ApplicationVersion;
import com.jobpilot.application.domain.ApplicationVersionCause;
import com.jobpilot.application.domain.ApplicationVersionKind;
import com.jobpilot.application.repository.InMemoryApplicationRepository;
import com.jobpilot.approval.domain.Approval;
import com.jobpilot.approval.repository.InMemoryApprovalRepository;
import com.jobpilot.approval.service.ApprovalAuditLog;
import com.jobpilot.approval.service.ApprovalService;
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
import com.jobpilot.resume.repository.InMemoryResumeVersionRepository;

/**
 * 版本写入锁协议与容量上限测试（E.10-C / N-7、N-9）。
 *
 * <h2>本类证明什么</h2>
 * <ol>
 *   <li><b>顺序</b>：三条生产写入路径（create / editContent / generate）都在
 *       "读版本水位 + 写版本"之前调用 {@code ApplicationRepository#lockByIdAndUserId}，
 *       且生成路径的锁晚于生成器选择（不把外部调用纳入锁范围）；</li>
 *   <li><b>一致锁序</b>：{@code consume} 同样是"父行锁 → 审批行当前读 → 版本水位当前读"；</li>
 *   <li><b>上限</b>：每个 {@code (application, kind)} 50 个，第 51 个 42211，
 *       失败不消耗版本号；memory 并发写入不会突破上限。</li>
 * </ol>
 *
 * <h2>本类不能证明什么（如实声明）</h2>
 * <p>内存替身的 {@code lockByIdAndUserId} 是 no-op，因此这里证明的是
 * <b>"调用顺序正确"</b>，不是"真实数据库锁生效"。后者只能由真实 MySQL 测试证明——
 * 相关用例见 {@code VersionLimitJdbcIntegrationTest}（Docker 未运行时全部 BLOCKED）。
 */
class ApplicationVersionLockProtocolTest {

    private static final long USER = 7L;

    private static final Instant NOW = Instant.parse("2026-11-30T10:00:00Z");

    /** 同一测试内的全局事件序（锁 / 水位读 / 版本写 / 生成器调用 / 审批读）。 */
    private final List<String> events = new ArrayList<>();

    private RecordingApplications applications;

    private InMemoryJobRepository jobs;

    private InMemoryResumeVersionRepository resumeVersions;

    private InMemoryJobMatchRepository jobMatches;

    private ClaimService claimService;

    private RecordingStore store;

    private RecordingGenerator generator;

    private ApplicationService service;

    private MaterialGenerationService generationService;

    private RecordingApprovalRepository approvals;

    private ApprovalService approvalService;

    private long jobId;

    // ------------------------------------------------------------------
    // 记录型替身
    // ------------------------------------------------------------------

    /** 记录父行锁调用。 */
    static class RecordingApplications extends InMemoryApplicationRepository {
        private final List<String> events;

        RecordingApplications(List<String> events) {
            this.events = events;
        }

        @Override
        public void lockByIdAndUserId(long userId, long applicationId) {
            events.add("lock");
            super.lockByIdAndUserId(userId, applicationId);
        }
    }

    /** 记录版本水位读取与版本写入。 */
    static class RecordingStore extends ApplicationMaterialStore {
        private final List<String> events;

        RecordingStore(List<String> events) {
            super(Clock.fixed(NOW, ZoneOffset.UTC));
            this.events = events;
        }

        @Override
        public synchronized ApplicationVersion appendVersion(
                long userId, long applicationId, ApplicationVersionKind kind,
                String content, ApplicationVersionCause cause, String generator) {
            events.add("append");
            return super.appendVersion(userId, applicationId, kind, content, cause, generator);
        }

        @Override
        public synchronized Optional<ApplicationVersion> findCurrentForUpdate(
                long userId, long applicationId, ApplicationVersionKind kind) {
            events.add("watermark");
            return super.findCurrentForUpdate(userId, applicationId, kind);
        }
    }

    /** 记录生成器调用（模拟"可能走网络的准备阶段"）。 */
    static class RecordingGenerator extends LocalTemplateMaterialGenerator {
        private final List<String> events;

        RecordingGenerator(List<String> events) {
            this.events = events;
        }

        @Override
        public MaterialGenerator.Selection selectFacts(
                long userId, ApplicationVersionKind kind, List<MaterialGenerator.Slot> slots) {
            events.add("generate");
            return super.selectFacts(userId, kind, slots);
        }
    }

    /** 记录审批侧的父行锁与当前读。 */
    static class RecordingApprovalRepository extends InMemoryApprovalRepository {
        private final List<String> events;

        RecordingApprovalRepository(List<String> events) {
            this.events = events;
        }

        @Override
        public void lockApplicationForApproval(long userId, long applicationId) {
            events.add("app-lock");
            super.lockApplicationForApproval(userId, applicationId);
        }

        @Override
        public synchronized Optional<Approval> findByIdAndUserIdForUpdate(long id, long userId) {
            events.add("approval-read");
            return super.findByIdAndUserIdForUpdate(id, userId);
        }

        @Override
        public synchronized int compareAndConsume(
                long id, long userId, com.jobpilot.approval.domain.ApprovalStatus expected,
                Instant consumedAt) {
            events.add("cas");
            return super.compareAndConsume(id, userId, expected, consumedAt);
        }
    }

    // ------------------------------------------------------------------
    // 夹具
    // ------------------------------------------------------------------

    @BeforeEach
    void setUp() {
        events.clear();
        applications = new RecordingApplications(events);
        jobs = new InMemoryJobRepository();
        resumeVersions = new InMemoryResumeVersionRepository();
        jobMatches = new InMemoryJobMatchRepository();
        claimService = new ClaimService(new InMemoryClaimRepository(),
                new InMemoryClaimEvidenceRepository(), new InMemoryClaimAuditLog(),
                new ConfiguredClaimFamilyIdentityRegistry(List.of()),
                Clock.fixed(NOW, ZoneOffset.UTC));
        store = new RecordingStore(events);
        generator = new RecordingGenerator(events);
        service = new ApplicationService(applications, jobs, resumeVersions, jobMatches,
                claimService, store);
        generationService = new MaterialGenerationService(applications, jobs, resumeVersions,
                jobMatches, claimService, store, generator);
        approvals = new RecordingApprovalRepository(events);
        approvalService = new ApprovalService(approvals, new ApprovalAuditLog(
                Clock.fixed(NOW, ZoneOffset.UTC)), applications, store,
                Clock.fixed(NOW, ZoneOffset.UTC));
        jobId = jobs.insert(new JobRepository.NewJob(
                USER, "platform", "s1", "d1", "Java 后端", "公司", "公司",
                "重庆", null, "JD",
                com.jobpilot.claim.domain.ClaimIds.sha256Hex("JD"),
                JobLifecycleStatus.ACTIVE, null)).id();
    }

    private long createApplication() {
        return service.create(USER,
                new ApplicationService.CreateCommand(jobId, null, null, "初稿", null))
                .application().id();
    }

    private void seedConfirmedStatement(String text) {
        String claimId = claimService.submitStatement(
                USER, new ClaimService.SubmitStatement(ClaimType.SKILL, text)).claimId();
        claimService.confirm(USER, claimId);
    }

    // ------------------------------------------------------------------
    // N-7：三条写入路径的锁顺序
    // ------------------------------------------------------------------

    @Test
    @DisplayName("N-7 create：首版本写入前先取父行锁（锁 → 追加）")
    void create_locksParentBeforeFirstVersion() {
        createApplication();

        assertThat(events).containsExactly("lock", "append");
    }

    @Test
    @DisplayName("N-7 editContent：先锁父行再读水位/写版本（锁 → 追加），且失败不写版本")
    void editContent_locksParentBeforeAppend() {
        long appId = createApplication();
        events.clear();

        service.editContent(USER, appId, new ApplicationService.EditCommand(
                ApplicationVersionKind.RESUME, "第二版正文"));

        assertThat(events).containsExactly("lock", "append");

        // 空白内容在取锁之前就被拒绝：不产生锁、不产生版本
        events.clear();
        org.assertj.core.api.Assertions.assertThatThrownBy(() -> service.editContent(USER, appId,
                new ApplicationService.EditCommand(ApplicationVersionKind.RESUME, "   ")))
                .isInstanceOf(BusinessException.class);
        assertThat(events).isEmpty();
        assertThat(service.versions(USER, appId)).hasSize(2);
    }

    @Test
    @DisplayName("N-7 generate：生成器调用（准备阶段）不持锁；锁必须先于水位读取与版本写入")
    void generate_locksAfterGeneratorAndBeforeWatermark() {
        seedConfirmedStatement("掌握 Java");
        long appId = createApplication();
        events.clear();

        generationService.generate(USER, appId,
                new MaterialGenerationService.GenerateCommand(ApplicationVersionKind.COVER, null));

        // 顺序铁证：generate（可能走网络）→ lock → watermark（当前读）→ append
        assertThat(events).containsExactly("generate", "lock", "watermark", "append");
    }

    @Test
    @DisplayName("N-7/N-2 consume：父行锁 → 审批行当前读 → 版本水位当前读 → 条件 UPDATE")
    void consume_keepsUnifiedLockOrder() {
        long appId = createApplication();
        ApplicationVersion v1 = service.versions(USER, appId).get(0);
        Approval approval = approvalService.approve(USER, appId,
                new ApprovalService.ApproveCommand(v1.id(), null));
        events.clear();

        approvalService.consume(USER, approval.id(),
                new ApprovalService.ConsumeCommand(v1.id(), v1.contentHash()));

        // 顺序断言：锁在最前，其后是审批行与版本水位的当前读，最后才是 CAS
        assertThat(events).startsWith("app-lock", "approval-read", "watermark", "cas");
        assertThat(events.indexOf("app-lock")).isLessThan(events.indexOf("approval-read"));
        assertThat(events.indexOf("app-lock")).isLessThan(events.indexOf("watermark"));
    }

    @Test
    @DisplayName("N-7 审批路径与版本写入路径使用同一把父行锁（同一 (userId, applicationId)）")
    void bothPaths_lockSameApplicationRow() {
        long appId = createApplication();
        ApplicationVersion v1 = service.versions(USER, appId).get(0);
        events.clear();

        // 版本写入路径
        service.editContent(USER, appId,
                new ApplicationService.EditCommand(ApplicationVersionKind.COVER, "求职信"));
        assertThat(events).containsExactly("lock", "append");

        // 审批路径：同一 applicationId 上的父行锁（接口不同、行相同）
        events.clear();
        approvalService.approve(USER, appId, new ApprovalService.ApproveCommand(
                service.versions(USER, appId).stream()
                        .filter(item -> item.kind() == ApplicationVersionKind.COVER)
                        .findFirst().orElseThrow().id(), null));
        assertThat(events).contains("app-lock");
        assertThat(events.indexOf("app-lock")).isLessThan(events.indexOf("watermark"));
    }

    // ------------------------------------------------------------------
    // N-9：上限口径与失败边界
    // ------------------------------------------------------------------

    @Test
    @DisplayName("N-9 上限按 kind 独立：resume 满 50 后 cover 仍可从 v1 开始")
    void limitIsPerKind() {
        long appId = createApplication();
        for (int versionNo = 2;
                versionNo <= ApplicationVersionRepositoryLimits.MAX; versionNo++) {
            service.editContent(USER, appId, new ApplicationService.EditCommand(
                    ApplicationVersionKind.RESUME, "第" + versionNo + "版"));
        }
        assertThat(service.versions(USER, appId)).hasSize(ApplicationVersionRepositoryLimits.MAX);

        // 同申请、另一种材料类型：全新计数
        ApplicationVersion cover = service.editContent(USER, appId,
                new ApplicationService.EditCommand(ApplicationVersionKind.COVER, "求职信正文"));
        assertThat(cover.versionNo()).isEqualTo(1);
        assertThat(cover.kind()).isEqualTo(ApplicationVersionKind.COVER);
    }

    @Test
    @DisplayName("N-9 第 51 个版本：42211，历史 50 个完整保留，失败不消耗版本号")
    void fiftyFirstVersionRejectedWithDedicatedCode() {
        long appId = createApplication();
        for (int versionNo = 2;
                versionNo <= ApplicationVersionRepositoryLimits.MAX; versionNo++) {
            service.editContent(USER, appId, new ApplicationService.EditCommand(
                    ApplicationVersionKind.RESUME, "第" + versionNo + "版"));
        }

        org.assertj.core.api.Assertions.assertThatThrownBy(() -> service.editContent(USER, appId,
                new ApplicationService.EditCommand(ApplicationVersionKind.RESUME, "第 51 版")))
                .isInstanceOf(BusinessException.class)
                .satisfies(ex -> assertThat(((BusinessException) ex).errorCode())
                        .isEqualTo(ApiErrorCode.APPLICATION_VERSION_LIMIT_REACHED));

        List<ApplicationVersion> all = service.versions(USER, appId);
        assertThat(all).hasSize(ApplicationVersionRepositoryLimits.MAX);
        assertThat(all.stream().mapToInt(ApplicationVersion::versionNo).max().orElseThrow())
                .isEqualTo(ApplicationVersionRepositoryLimits.MAX);
        // 首尾哈希未变（未被裁剪/覆盖）
        assertThat(all.get(all.size() - 1).content()).isEqualTo("初稿");
        assertThat(all.get(0).content())
                .isEqualTo("第" + ApplicationVersionRepositoryLimits.MAX + "版");
    }

    @Test
    @DisplayName("N-9 memory 并发创建：60 并发只能写下 50 个，其余全部 42211，版本号 1..50 无重复")
    void concurrentEditNeverExceedsLimit() throws Exception {
        long appId = createApplication(); // 已有 v1
        int threads = 60;
        int allowedMore = ApplicationVersionRepositoryLimits.MAX - 1;

        AtomicInteger success = new AtomicInteger();
        AtomicInteger limited = new AtomicInteger();
        AtomicInteger unexpected = new AtomicInteger();
        CountDownLatch gate = new CountDownLatch(1);
        ExecutorService pool = Executors.newFixedThreadPool(16);
        try {
            List<java.util.concurrent.Future<?>> futures = new ArrayList<>();
            for (int index = 0; index < threads; index++) {
                final int seq = index;
                futures.add(pool.submit(() -> {
                    try {
                        gate.await();
                        service.editContent(USER, appId, new ApplicationService.EditCommand(
                                ApplicationVersionKind.RESUME, "并发第" + seq + "版"));
                        success.incrementAndGet();
                    } catch (BusinessException ex) {
                        if (ex.errorCode() == ApiErrorCode.APPLICATION_VERSION_LIMIT_REACHED) {
                            limited.incrementAndGet();
                        } else {
                            unexpected.incrementAndGet();
                        }
                    } catch (InterruptedException ex) {
                        Thread.currentThread().interrupt();
                        unexpected.incrementAndGet();
                    }
                }));
            }
            gate.countDown();
            for (java.util.concurrent.Future<?> future : futures) {
                future.get(30, TimeUnit.SECONDS);
            }
        } finally {
            pool.shutdownNow();
        }

        assertThat(unexpected.get()).as("不得出现 42211 之外的失败").isZero();
        assertThat(success.get()).isEqualTo(allowedMore);
        assertThat(limited.get()).isEqualTo(threads - allowedMore);
        List<ApplicationVersion> all = service.versions(USER, appId);
        assertThat(all).hasSize(ApplicationVersionRepositoryLimits.MAX);
        assertThat(all.stream().map(ApplicationVersion::versionNo).distinct().count())
                .isEqualTo(ApplicationVersionRepositoryLimits.MAX);
        assertThat(all.stream().mapToInt(ApplicationVersion::versionNo).max().orElseThrow())
                .isEqualTo(ApplicationVersionRepositoryLimits.MAX);
    }

    /** 上限常量别名：避免测试里直接依赖实现类的常量，指向端口权威定义。 */
    private static final class ApplicationVersionRepositoryLimits {
        static final int MAX =
                com.jobpilot.application.repository.ApplicationVersionRepository
                        .MAX_VERSIONS_PER_KIND;

        private ApplicationVersionRepositoryLimits() {
        }
    }

    // ------------------------------------------------------------------
    // N-7：Spring 事务代理是否真的生效（不需要数据库）
    // ------------------------------------------------------------------

    /** 只打开事务基础设施，事务管理器由测试提供（不连库）。 */
    @org.springframework.context.annotation.Configuration
    @org.springframework.transaction.annotation.EnableTransactionManagement
    static class TxEnabledConfiguration {
    }

    /** 计数型事务管理器：只证明"事务被开启/提交/回滚"，不触碰任何资源。 */
    static final class CountingTransactionManager
            extends org.springframework.transaction.support.AbstractPlatformTransactionManager {

        private static final long serialVersionUID = 1L;

        final AtomicInteger begun = new AtomicInteger();
        final AtomicInteger committed = new AtomicInteger();
        final AtomicInteger rolledBack = new AtomicInteger();

        @Override
        protected Object doGetTransaction() {
            return new Object();
        }

        @Override
        protected void doBegin(Object transaction,
                org.springframework.transaction.TransactionDefinition definition) {
            begun.incrementAndGet();
        }

        @Override
        protected void doCommit(org.springframework.transaction.support.DefaultTransactionStatus status) {
            committed.incrementAndGet();
        }

        @Override
        protected void doRollback(
                org.springframework.transaction.support.DefaultTransactionStatus status) {
            rolledBack.incrementAndGet();
        }
    }

    @Test
    @DisplayName("N-7 editContent 经 Spring 代理后确实开启事务：成功提交、业务异常回滚")
    void editContentRunsInsideRealTransactionBoundary() {
        long appId = createApplication();
        CountingTransactionManager txManager = new CountingTransactionManager();

        try (org.springframework.context.annotation.AnnotationConfigApplicationContext context =
                     new org.springframework.context.annotation.AnnotationConfigApplicationContext()) {
            context.register(TxEnabledConfiguration.class);
            context.registerBean(org.springframework.transaction.PlatformTransactionManager.class,
                    () -> txManager);
            context.registerBean("applicationService", ApplicationService.class,
                    () -> new ApplicationService(applications, jobs, resumeVersions, jobMatches,
                            claimService, store));
            context.refresh();

            ApplicationService proxied = context.getBean(ApplicationService.class);
            // 代理确实存在（否则 @Transactional 静默失效）
            assertThat(org.springframework.aop.support.AopUtils.isAopProxy(proxied)).isTrue();

            proxied.editContent(USER, appId, new ApplicationService.EditCommand(
                    ApplicationVersionKind.RESUME, "事务内写入"));
            assertThat(txManager.begun.get()).isEqualTo(1);
            assertThat(txManager.committed.get()).isEqualTo(1);
            assertThat(txManager.rolledBack.get()).isZero();

            // 业务异常（空白内容）→ 回滚，且不写版本
            int before = service.versions(USER, appId).size();
            org.assertj.core.api.Assertions.assertThatThrownBy(() -> proxied.editContent(
                    USER, appId, new ApplicationService.EditCommand(
                            ApplicationVersionKind.RESUME, "  ")))
                    .isInstanceOf(BusinessException.class);
            assertThat(txManager.begun.get()).isEqualTo(2);
            assertThat(txManager.rolledBack.get()).isEqualTo(1);
            assertThat(service.versions(USER, appId)).hasSize(before);
        }
    }
}
