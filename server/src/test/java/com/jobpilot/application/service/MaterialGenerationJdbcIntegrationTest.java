package com.jobpilot.application.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.time.Clock;
import java.util.List;
import java.util.Map;

import javax.sql.DataSource;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.aop.support.AopUtils;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.test.util.AopTestUtils;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.EnableTransactionManagement;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;

import tools.jackson.databind.json.JsonMapper;

import com.jobpilot.application.domain.Application;
import com.jobpilot.application.domain.ApplicationEnums;
import com.jobpilot.application.domain.ApplicationStatus;
import com.jobpilot.application.domain.ApplicationVersionKind;
import com.jobpilot.application.domain.GenerationClaimRef;
import com.jobpilot.application.domain.GenerationClaimRefRole;
import com.jobpilot.application.repository.ApplicationMaterialRepository;
import com.jobpilot.application.repository.ApplicationRepository;
import com.jobpilot.application.repository.GenerationClaimRefRepository;
import com.jobpilot.application.repository.JdbcApplicationMaterialRepository;
import com.jobpilot.application.repository.JdbcApplicationRepository;
import com.jobpilot.claim.audit.ClaimAuditAction;
import com.jobpilot.claim.audit.ClaimAuditLog;
import com.jobpilot.claim.audit.InMemoryClaimAuditLog;
import com.jobpilot.claim.audit.JdbcClaimAuditLog;
import com.jobpilot.claim.domain.Claim;
import com.jobpilot.claim.domain.ClaimEvidence;
import com.jobpilot.claim.domain.ClaimIds;
import com.jobpilot.claim.domain.ClaimLocator;
import com.jobpilot.claim.domain.ClaimSourceType;
import com.jobpilot.claim.domain.ClaimType;
import com.jobpilot.claim.domain.ClaimVerificationStatus;
import com.jobpilot.claim.domain.EvidenceType;
import com.jobpilot.claim.repository.ClaimEvidenceRepository;
import com.jobpilot.claim.repository.ClaimRepository;
import com.jobpilot.claim.repository.JdbcClaimEvidenceRepository;
import com.jobpilot.claim.repository.JdbcClaimRepository;
import com.jobpilot.claim.service.ClaimFamilyIdentityRegistry;
import com.jobpilot.claim.service.ClaimService;
import com.jobpilot.claim.service.ConfiguredClaimFamilyIdentityRegistry;
import com.jobpilot.common.api.ApiErrorCode;
import com.jobpilot.common.exception.BusinessException;
import com.jobpilot.job.domain.Job;
import com.jobpilot.job.domain.JobLifecycleStatus;
import com.jobpilot.job.repository.JdbcJobRepository;
import com.jobpilot.job.repository.JobRepository;
import com.jobpilot.match.repository.JdbcJobMatchRepository;
import com.jobpilot.match.repository.JobMatchRepository;
import com.jobpilot.resume.domain.Resume;
import com.jobpilot.resume.domain.ResumeFileType;
import com.jobpilot.resume.domain.ResumeParseStatus;
import com.jobpilot.resume.domain.ResumeSource;
import com.jobpilot.resume.domain.ResumeVersion;
import com.jobpilot.resume.repository.JdbcResumeRepository;
import com.jobpilot.resume.repository.JdbcResumeVersionRepository;
import com.jobpilot.resume.repository.ResumeRepository;
import com.jobpilot.resume.repository.ResumeVersionRepository;
import com.jobpilot.testsupport.TestDatabases;
import com.jobpilot.user.domain.User;
import com.jobpilot.user.repository.JdbcUserRepository;

/**
 * 材料生成链路的<b>真实 MySQL</b> 集成测试（E.10-B 第二阶段）。
 *
 * <h2>测什么</h2>
 * 用真实 Spring 事务代理 + 真实 JDBC 仓储（申请 / 版本 / 引用 / Claim / Evidence），
 * 从 {@link MaterialGenerationService#generate} 这个真实入口出发，验证：
 * 版本与引用真正落库、引用字段与生成结果一致、无事实 422 不建版本、
 * 引用写入失败时事务整体回滚、生成器失败零残留、追溯字段完整、用户隔离。
 *
 * <h2>只替身两处（其余全真实）</h2>
 * <ul>
 *   <li><b>生成器</b>：{@link ScriptedGenerator} 实现现有 {@link MaterialGenerator} 接口，
 *       只返回 Claim ID（无文本通道）——与生产 local-template-v1 同一契约；</li>
 *   <li><b>Claim 审计日志</b>：{@link InMemoryClaimAuditLog}（本测试不验证审计表）。</li>
 * </ul>
 * 事务管理器、{@link ApplicationMaterialRepository}、Claim 准入、组装器<b>全部真实</b>——
 * 不 mock 整个仓储来"声称"验证了回滚。
 *
 * <h2>库与隔离</h2>
 * 连接目标唯一来源 {@link TestDatabases}（库名编译期常量 {@code jobpilot_test}，
 * 不接受 {@code DB_NAME} 覆盖）。所有数据用 {@link #TAG} 唯一标识，
 * {@code @AfterAll} 只按 {@code user_id IN (A, B)} 清理本测试自建记录，按外键顺序删除。
 *
 * <h2>数据库不可达时</h2>
 * Docker/MySQL 未运行时<b>不执行任何 DB 用例</b>（{@code assumeTrue} → Skipped /
 * 报告中记 BLOCKED），也不启动容器、不建库、不执行迁移；
 * 仅装配类用例（不连库）仍真实执行。
 */
class MaterialGenerationJdbcIntegrationTest {

    private static final String BLOCKED = "BLOCKED：jobpilot_test 不可达（Docker Desktop/MySQL 未运行）"
            + "——真实 JDBC 用例不执行，不得以内存替身冒充";

    /** 每次运行唯一标识（用小写十六进制，claim/family id 只允许 ascii）。 */
    private static final String TAG = Long.toHexString(System.nanoTime());

    private static final String CONTENT = "张三\n6 年 Java 后端开发经验，熟悉 Spring Boot";

    private static final String TEXT_EXPERIENCE = "6 年 Java 后端开发经验";

    private static final String TEXT_SKILL = "熟悉 Spring Boot";

    private static final String JD = "任职要求：\n1. 熟悉 Spring Boot\n2. 5 年以上后端经验";

    private static AnnotationConfigApplicationContext ctx;

    private static JdbcTemplate jdbc;

    private static MaterialGenerationService service;

    private static MaterialGenerationService refWriteFailingService;

    private static ApplicationMaterialRepository store;

    private static ScriptedGenerator generator;

    private static boolean seeded;

    private static long userA;

    private static long userB;

    private static long resumeVersionA;

    private static long jobA;

    private static long jobB;

    private static long appA;

    private static long appNoFacts;

    private static String familyExperience;

    private static String claimIdExperience;

    private static String evidenceIdExperience;

    private static String familySkill;

    private static String claimIdSkill;

    private static String evidenceIdSkill;

    // ------------------------------------------------------------------
    // 生命周期
    // ------------------------------------------------------------------

    @BeforeAll
    static void bootContext() {
        // 只加载本测试的最小上下文：数据源 + JdbcTemplate + 真实事务管理器 + 真实仓储 + 真实服务。
        // DriverManagerDataSource 懒连接：MySQL 不可达时上下文仍能装配（装配用例据此可跑）。
        ctx = new AnnotationConfigApplicationContext(JdbcWiring.class);
        jdbc = ctx.getBean(JdbcTemplate.class);
        service = ctx.getBean("materialGenerationService", MaterialGenerationService.class);
        refWriteFailingService = ctx.getBean(
                "refWriteFailingGenerationService", MaterialGenerationService.class);
        store = ctx.getBean("applicationMaterialRepository", ApplicationMaterialRepository.class);
        generator = ctx.getBean(ScriptedGenerator.class);
    }

    @BeforeEach
    void seedOnceWhenReachable() {
        if (!seeded && TestDatabases.reachable()) {
            seed();
            seeded = true;
        }
    }

    @AfterAll
    static void cleanupAndClose() {
        try {
            if (seeded) {
                cleanup();
            }
        } finally {
            if (ctx != null) {
                ctx.close();
            }
        }
    }

    // ------------------------------------------------------------------
    // 装配（不连库也真实执行）
    // ------------------------------------------------------------------

    @Test
    @DisplayName("装配：真实 JDBC 材料仓储 + Spring 事务代理（无数据库也可验证）")
    void contextWiresRealJdbcRepositoriesAndTransactionalProxy() {
        // 仓储被 JDK 事务代理包住是**期望行为**：说明 @Transactional 拦截真实生效；
        // 目标对象仍是 JdbcApplicationMaterialRepository（不是内存替身）。
        assertThat(AopUtils.isAopProxy(store))
                .as("ApplicationMaterialRepository 的 @Transactional 需要 Spring 代理")
                .isTrue();
        Object storeTarget = AopTestUtils.getTargetObject(store);
        assertThat(storeTarget).isInstanceOf(JdbcApplicationMaterialRepository.class);
        Object failingStore = ctx.getBean("refWriteFailingMaterialRepository");
        assertThat(AopUtils.isAopProxy(failingStore)).isTrue();
        Object failingTarget = AopTestUtils.getTargetObject(failingStore);
        assertThat(failingTarget)
                .isInstanceOf(RefWriteFailingStore.class)
                .isInstanceOf(JdbcApplicationMaterialRepository.class);

        // AI 选择必须在事务外：服务本身不再整体加 @Transactional（否则网络调用会占用数据库连接）；
        // 提交阶段的原子性由 TransactionTemplate + 真实事务管理器保证（见引用写入失败用例）。
        assertThat(AopUtils.isAopProxy(service))
                .as("服务不应整体被 @Transactional 代理（事务只包裹提交阶段）")
                .isFalse();
        assertThat(AopUtils.isAopProxy(refWriteFailingService)).isFalse();
        assertThat(ctx.getBean(ClaimService.class)).isNotNull();
    }

    // ------------------------------------------------------------------
    // A. 成功生成
    // ------------------------------------------------------------------

    @Test
    @DisplayName("A 成功生成：版本与引用真实落库，引用字段与生成结果一致")
    void successWritesVersionAndRefs() {
        assumeTrue(seeded, BLOCKED);
        int versionsBefore = versionCount(appA);
        int refsBefore = refCount(appA);

        MaterialGenerationService.GenerationOutcome outcome = generate(appA);

        // 关键回归：生成器选择（可能走 AI 网络）必须在事务外执行，不能占用数据库连接
        assertThat(generator.transactionActiveDuringSelection)
                .as("生成器选择期间不应存在活动事务")
                .isFalse();

        // 版本：真实落库、version_no 递增、generator 如实标注
        assertThat(outcome.version().id()).isPositive();
        assertThat(outcome.generator()).isEqualTo("generation:" + ScriptedGenerator.ID);
        Map<String, Object> versionRow = jdbc.queryForMap(
                "SELECT application_id, kind, version_no, generator, cause "
                        + "FROM application_versions WHERE user_id = ? AND id = ?",
                userA, outcome.version().id());
        assertThat(((Number) versionRow.get("application_id")).longValue()).isEqualTo(appA);
        assertThat(versionRow.get("kind")).hasToString("cover");
        assertThat(((Number) versionRow.get("version_no")).intValue())
                .isEqualTo(versionsBefore + 1);
        assertThat(versionRow.get("generator")).hasToString("generation:" + ScriptedGenerator.ID);
        assertThat(versionCount(appA)).isEqualTo(versionsBefore + 1);
        assertThat(refCount(appA)).isEqualTo(refsBefore + 2);

        // 引用：claim_id / evidence_id / role / bullet_index 与生成结果一致
        List<GenerationClaimRef> refs = store.findRefs(userA, outcome.version().id());
        assertThat(refs).hasSize(2);
        assertThat(refs).extracting(GenerationClaimRef::claimId)
                .containsExactlyInAnyOrder(claimIdExperience, claimIdSkill);
        assertThat(refs).extracting(GenerationClaimRef::bulletIndex).containsExactly(0, 1);
        assertThat(refs.get(0).role()).isEqualTo(GenerationClaimRefRole.PRIMARY);
        assertThat(refs.get(1).role()).isEqualTo(GenerationClaimRefRole.SUPPORTING);
        assertThat(refs).allSatisfy(ref -> {
            assertThat(ref.userId()).isEqualTo(userA);
            assertThat(ref.applicationVersionId()).isEqualTo(outcome.version().id());
            assertThat(ref.evidenceId()).isIn(evidenceIdExperience, evidenceIdSkill);
        });
        // evidence_id 与 claim_id 必须属于同一条证据（不允许错配）
        for (GenerationClaimRef ref : refs) {
            String owner = jdbc.queryForObject(
                    "SELECT claim_id FROM claim_evidence WHERE user_id = ? AND evidence_id = ?",
                    String.class, userA, ref.evidenceId());
            assertThat(owner).isEqualTo(ref.claimId());
        }

        // content 与 refs 同源：两条事实文本都在正文里
        assertThat(outcome.version().content())
                .contains(TEXT_EXPERIENCE)
                .contains(TEXT_SKILL);
    }

    // ------------------------------------------------------------------
    // B. 无可用 verified Claim
    // ------------------------------------------------------------------

    @Test
    @DisplayName("B 无可用 verified Claim：422 42207，零版本零引用（不回退简历原文）")
    void noAdmissibleFactsReturns422() {
        assumeTrue(seeded, BLOCKED);
        int versionsBefore = versionCount(appNoFacts);
        int refsBefore = refCount(appNoFacts);

        assertThatThrownBy(() -> generate(appNoFacts))
                .isInstanceOf(BusinessException.class)
                .satisfies(ex -> assertThat(((BusinessException) ex).errorCode())
                        .isEqualTo(ApiErrorCode.NO_ADMISSIBLE_FACTS));

        assertThat(versionCount(appNoFacts)).isEqualTo(versionsBefore);
        assertThat(refCount(appNoFacts)).isEqualTo(refsBefore);
        // 不留下任何该申请的新版本（含"用简历原文兜底"的痕迹）
        assertThat(jdbc.queryForObject(
                "SELECT COUNT(*) FROM application_versions WHERE application_id = ?",
                Integer.class, appNoFacts)).isZero();
    }

    // ------------------------------------------------------------------
    // C. 引用写入失败（真实 FK 冲突）
    // ------------------------------------------------------------------

    @Test
    @DisplayName("C 引用写入失败：真实数据库写入异常 → 事务回滚，零版本零引用")
    void refWriteFailureRollsBackEverything() {
        assumeTrue(seeded, BLOCKED);
        int versionsBefore = versionCount(appA);
        int refsBefore = refCount(appA);

        // 故障注入发生在"版本已创建、引用写入期间"：子类先执行一条真实 INSERT，
        // 引用不存在的 claim_id → 被 fk_genrefs_user_claim 拒绝（真实数据库故障，
        // 不是 mock 抛异常），随后事务整体回滚。
        assertThatThrownBy(() -> refWriteFailingService.generate(
                userA, appA, new MaterialGenerationService.GenerateCommand(
                        ApplicationVersionKind.COVER, null)))
                .isInstanceOf(DataIntegrityViolationException.class)
                .isNotInstanceOf(BusinessException.class);

        assertThat(versionCount(appA)).as("事务回滚后不得残留新版本").isEqualTo(versionsBefore);
        assertThat(refCount(appA)).as("事务回滚后不得残留部分引用").isEqualTo(refsBefore);
    }

    // ------------------------------------------------------------------
    // D. 生成失败
    // ------------------------------------------------------------------

    @Test
    @DisplayName("D 生成器异常：零版本零引用（失败发生在版本创建之前，无需补偿）")
    void generatorFailureLeavesNothing() {
        assumeTrue(seeded, BLOCKED);
        int versionsBefore = versionCount(appA);
        int refsBefore = refCount(appA);

        generator.failNext = true;
        try {
            assertThatThrownBy(() -> generate(appA))
                    .isInstanceOf(IllegalStateException.class)
                    .hasMessageContaining("e10b injected generator failure");
        } finally {
            generator.failNext = false;
        }

        assertThat(versionCount(appA)).isEqualTo(versionsBefore);
        assertThat(refCount(appA)).isEqualTo(refsBefore);
    }

    // ------------------------------------------------------------------
    // E. Evidence 与 Claim 追溯
    // ------------------------------------------------------------------

    @Test
    @DisplayName("E 追溯：引用保留 claim_id/evidence_id；证据仍绑定 resume_version；locator 四键齐备（paragraph 可为 NULL）")
    void refsAndEvidenceRemainTraceable() {
        assumeTrue(seeded, BLOCKED);

        MaterialGenerationService.GenerationOutcome outcome = generate(appA);
        List<GenerationClaimRef> refs = store.findRefs(userA, outcome.version().id());
        assertThat(refs).hasSize(2);

        for (GenerationClaimRef ref : refs) {
            Map<String, Object> evidenceRow = jdbc.queryForMap(
                    "SELECT resume_version_id, claim_id FROM claim_evidence "
                            + "WHERE user_id = ? AND evidence_id = ?",
                    userA, ref.evidenceId());
            assertThat(((Number) evidenceRow.get("resume_version_id")).longValue())
                    .as("证据必须仍锚定原简历版本")
                    .isEqualTo(resumeVersionA);
            assertThat(evidenceRow.get("claim_id")).isEqualTo(ref.claimId());

            // locator 四键必须齐备（JSON_CONTAINS_PATH 对显式 null 也算存在）
            Integer keysPresent = jdbc.queryForObject(
                    "SELECT JSON_CONTAINS_PATH(locator, 'all', "
                            + "'$.page', '$.paragraph', '$.char_start', '$.char_end') "
                            + "FROM claim_evidence WHERE user_id = ? AND evidence_id = ?",
                    Integer.class, userA, ref.evidenceId());
            assertThat(keysPresent).as("locator 四键齐备").isEqualTo(1);
        }

        // 第二条证据的 paragraph 为显式 NULL：键在、值为 JSON null（E.9-R2 语义未被破坏）
        String paragraphType = jdbc.queryForObject(
                "SELECT JSON_TYPE(JSON_EXTRACT(locator, '$.paragraph')) "
                        + "FROM claim_evidence WHERE user_id = ? AND evidence_id = ?",
                String.class, userA, evidenceIdSkill);
        assertThat(paragraphType).isEqualTo("NULL");
        String pageType = jdbc.queryForObject(
                "SELECT JSON_TYPE(JSON_EXTRACT(locator, '$.page')) "
                        + "FROM claim_evidence WHERE user_id = ? AND evidence_id = ?",
                String.class, userA, evidenceIdExperience);
        assertThat(pageType).isEqualTo("INTEGER");
    }

    // ------------------------------------------------------------------
    // F. 用户隔离
    // ------------------------------------------------------------------

    @Test
    @DisplayName("F 用户隔离：他人申请 40409；引用归属当前用户；他人 Claim 不进入")
    void crossUserIsolation() {
        assumeTrue(seeded, BLOCKED);

        assertThatThrownBy(() -> service.generate(userB, appA,
                new MaterialGenerationService.GenerateCommand(ApplicationVersionKind.COVER, null)))
                .isInstanceOf(BusinessException.class)
                .satisfies(ex -> assertThat(((BusinessException) ex).errorCode())
                        .isEqualTo(ApiErrorCode.APPLICATION_NOT_FOUND));

        MaterialGenerationService.GenerationOutcome outcome = generate(appA);
        List<GenerationClaimRef> refs = store.findRefs(userA, outcome.version().id());
        assertThat(refs).allSatisfy(ref -> assertThat(ref.userId()).isEqualTo(userA));
        // B 用户的 Claim 不在本次引用里
        assertThat(refs).extracting(GenerationClaimRef::claimId)
                .doesNotContain("c_e10b_" + TAG + "_b_v1");
        // B 自己也看不到 A 的引用快照
        assertThat(store.findRefs(userB, outcome.version().id())).isEmpty();
    }

    // ------------------------------------------------------------------
    // 种子 / 清理 / 辅助
    // ------------------------------------------------------------------

    private static void seed() {
        JdbcTemplate j = jdbc;
        JdbcUserRepository users = new JdbcUserRepository(j);
        JdbcResumeRepository resumes = new JdbcResumeRepository(j);
        JdbcResumeVersionRepository versions = new JdbcResumeVersionRepository(
                j, JsonMapper.builder().build());
        JdbcClaimRepository claims = new JdbcClaimRepository(j);
        JdbcClaimEvidenceRepository evidence =
                new JdbcClaimEvidenceRepository(j, JsonMapper.builder().build());
        JdbcJobRepository jobs = new JdbcJobRepository(j);
        JdbcApplicationRepository applications = new JdbcApplicationRepository(j);

        User createdA = users.insert("e10b-" + TAG + "-a@test.local", "E10B A", HASH);
        User createdB = users.insert("e10b-" + TAG + "-b@test.local", "E10B B", HASH);
        userA = createdA.id();
        userB = createdB.id();

        Resume resumeA = resumes.insert(new ResumeRepository.NewResume(
                userA, "E10B 简历", "users/" + userA + "/e10b-" + TAG + ".pdf",
                ResumeFileType.PDF, "a".repeat(64), ResumeParseStatus.SUCCEEDED));
        ResumeVersion versionA = versions.create(
                userA, resumeA.id(), 1, CONTENT, ResumeSource.PARSE);
        resumeVersionA = versionA.id();
        // 无事实版本：结构合法但没有任何 Claim 证据锚定其上
        versions.create(userA, resumeA.id(), 2, CONTENT, ResumeSource.PARSE);

        familyExperience = "cf_e10b_" + TAG + "_exp";
        claimIdExperience = "c_e10b_" + TAG + "_exp_v1";
        Claim claimExperience = claims.insert(new ClaimRepository.NewClaim(
                userA, familyExperience, claimIdExperience, 1, ClaimType.EXPERIENCE,
                TEXT_EXPERIENCE, ClaimIds.sha256Hex(TEXT_EXPERIENCE),
                ClaimSourceType.RESUME_PARSED, ClaimVerificationStatus.VERIFIED, null, null));
        evidenceIdExperience = ClaimIds.newEvidenceId();
        evidence.insert(new ClaimEvidenceRepository.NewEvidence(
                userA, claimExperience.claimId(), familyExperience, resumeVersionA,
                evidenceIdExperience, EvidenceType.RESUME_EXCERPT, TEXT_EXPERIENCE,
                locatorOf(TEXT_EXPERIENCE, 2), null, null, null, null, null, null, null));

        familySkill = "cf_e10b_" + TAG + "_skill";
        claimIdSkill = "c_e10b_" + TAG + "_skill_v1";
        Claim claimSkill = claims.insert(new ClaimRepository.NewClaim(
                userA, familySkill, claimIdSkill, 1, ClaimType.SKILL,
                TEXT_SKILL, ClaimIds.sha256Hex(TEXT_SKILL),
                ClaimSourceType.RESUME_PARSED, ClaimVerificationStatus.VERIFIED, null, null));
        evidenceIdSkill = ClaimIds.newEvidenceId();
        // 第二条证据：page 与 paragraph 都显式 null（四键仍齐备）——验证 R-2 语义在落库后不被破坏
        evidence.insert(new ClaimEvidenceRepository.NewEvidence(
                userA, claimSkill.claimId(), familySkill, resumeVersionA,
                evidenceIdSkill, EvidenceType.RESUME_EXCERPT, TEXT_SKILL,
                locatorOf(TEXT_SKILL, null), null, null, null, null, null, null, null));

        // B 用户：一条 verified 事实，用于验证"他人 Claim 不进入当前用户生成"
        String familyB = "cf_e10b_" + TAG + "_b";
        String claimIdB = "c_e10b_" + TAG + "_b_v1";
        Claim claimB = claims.insert(new ClaimRepository.NewClaim(
                userB, familyB, claimIdB, 1, ClaimType.SKILL,
                TEXT_SKILL, ClaimIds.sha256Hex(TEXT_SKILL),
                ClaimSourceType.USER_PROVIDED, ClaimVerificationStatus.VERIFIED, null, null));
        // user_statement 证据必须引用一条<b>真实存在</b>的确认审计：
        //   V14 FK3 (user_id, confirmation_log_id) → action_logs(user_id, id)
        //   V14 CHK-2  user_statement → confirmation_log_id IS NOT NULL
        // 生产路径是"先写审计、再写证据、最后改状态"（ddl-spec §3.7 顺序不可颠倒），
        // 这里复用同一端口（ClaimAuditLog）按同一顺序构造，不伪造 id、不写裸 SQL。
        long confirmationLogIdB = new JdbcClaimAuditLog(j).record(
                userB, ClaimAuditAction.CLAIM_CONFIRM, claimB.id(), null, null);
        evidence.insert(new ClaimEvidenceRepository.NewEvidence(
                userB, claimB.claimId(), familyB, null, ClaimIds.newEvidenceId(),
                EvidenceType.USER_STATEMENT, TEXT_SKILL,
                null, com.jobpilot.claim.domain.StatementSource.MANUAL_EDIT, null,
                confirmationLogIdB,
                null, null, null, null));

        jobA = jobs.insert(new JobRepository.NewJob(
                userA, "manual", null, "e10b-" + TAG + "-job-a",
                "后端工程师", "某公司", "某公司", "重庆", null, JD, "b".repeat(64),
                JobLifecycleStatus.ACTIVE, null)).id();
        jobB = jobs.insert(new JobRepository.NewJob(
                userA, "manual", null, "e10b-" + TAG + "-job-b",
                "平台工程师", "另一公司", "另一公司", "重庆", null, JD, "b".repeat(64),
                JobLifecycleStatus.ACTIVE, null)).id();

        appA = applications.insert(new ApplicationRepository.NewApplication(
                userA, jobA, resumeVersionA, ApplicationStatus.DRAFTED,
                ApplicationEnums.Source.MANUAL, "e10b-" + TAG)).id();
        // 绑到"无事实"版本 + 独立职位，避免与 appA 的唯一键/语义混淆
        long emptyVersionId = jdbc.queryForObject(
                "SELECT id FROM resume_versions WHERE user_id = ? AND resume_id = ? AND version_no = 2",
                Long.class, userA, resumeA.id());
        appNoFacts = applications.insert(new ApplicationRepository.NewApplication(
                userA, jobB, emptyVersionId, ApplicationStatus.DRAFTED,
                ApplicationEnums.Source.MANUAL, "e10b-" + TAG + "-nofacts")).id();
    }

    private static ClaimLocator locatorOf(String text, Integer paragraph) {
        int start = CONTENT.indexOf(text);
        return new ClaimLocator(1, paragraph, start, start + text.length());
    }

    private static void cleanup() {
        // 按外键依赖顺序删除；只动本测试创建的两个用户的数据
        jdbc.update("UPDATE resumes SET current_version_id = NULL WHERE user_id IN (?, ?)",
                userA, userB);
        jdbc.update("DELETE FROM generation_claim_refs WHERE user_id IN (?, ?)", userA, userB);
        jdbc.update("DELETE FROM application_versions WHERE user_id IN (?, ?)", userA, userB);
        jdbc.update("DELETE FROM applications WHERE user_id IN (?, ?)", userA, userB);
        jdbc.update("UPDATE claim_evidence SET superseded_by_evidence_id = NULL "
                + "WHERE user_id IN (?, ?)", userA, userB);
        jdbc.update("DELETE FROM claim_evidence WHERE user_id IN (?, ?)", userA, userB);
        jdbc.update("UPDATE claims SET supersedes_id = NULL WHERE user_id IN (?, ?)",
                userA, userB);
        jdbc.update("DELETE FROM claims WHERE user_id IN (?, ?)", userA, userB);
        jdbc.update("DELETE FROM resume_versions WHERE user_id IN (?, ?)", userA, userB);
        jdbc.update("DELETE FROM resumes WHERE user_id IN (?, ?)", userA, userB);
        jdbc.update("DELETE FROM jobs WHERE user_id IN (?, ?)", userA, userB);
        // user_statement 证据现在引用真实确认审计（action_logs），FK fk_action_logs_user
        // 要求先删审计再删用户——顺序与 ApprovalJdbcConcurrencyIntegrationTest#cleanup 一致。
        jdbc.update("DELETE FROM action_logs WHERE user_id IN (?, ?)", userA, userB);
        jdbc.update("DELETE FROM users WHERE id IN (?, ?)", userA, userB);
    }

    private static MaterialGenerationService.GenerationOutcome generate(long applicationId) {
        return service.generate(userA, applicationId,
                new MaterialGenerationService.GenerateCommand(ApplicationVersionKind.COVER, null));
    }

    private static int versionCount(long applicationId) {
        return jdbc.queryForObject(
                "SELECT COUNT(*) FROM application_versions WHERE user_id = ? AND application_id = ?",
                Integer.class, userA, applicationId);
    }

    private static int refCount(long applicationId) {
        return jdbc.queryForObject(
                "SELECT COUNT(*) FROM generation_claim_refs r "
                        + "JOIN application_versions v ON v.id = r.application_version_id "
                        + "WHERE v.application_id = ?",
                Integer.class, applicationId);
    }

    private static final String HASH = "$argon2id$v=19$m=19456,t=2,p=1$"
            + "e10be10be10be10b$hashhashhashhashhashhashhashhash";

    // ------------------------------------------------------------------
    // 最小 Spring 装配（真实事务管理器 + 真实 JDBC 仓储）
    // ------------------------------------------------------------------

    /** 可编程生成器替身：只返回 Claim ID（生产契约）；可在 D 场景注入确定性失败。 */
    static class ScriptedGenerator implements MaterialGenerator {

        static final String ID = "e10b-test-generator";

        volatile boolean failNext;

        /** 选择发生时是否处于活动事务（回归：AI 选择必须在事务外）。 */
        volatile boolean transactionActiveDuringSelection;

        @Override
        public String generatorId() {
            return ID;
        }

        @Override
        public Selection selectFacts(long userId, ApplicationVersionKind kind, List<Slot> slots) {
            transactionActiveDuringSelection =
                    TransactionSynchronizationManager.isActualTransactionActive();
            if (failNext) {
                throw new IllegalStateException("e10b injected generator failure");
            }
            return new Selection(slots.stream().map(Slot::claimId).toList());
        }
    }

    /**
     * 引用写入故障注入：在<b>版本创建之后、真实 save 之前</b>执行一条必然失败的真实 INSERT
     * （引用不存在的 claim_id → 复合外键拒绝）。
     *
     * <p>它仍是 {@link JdbcApplicationMaterialRepository} 本身（真实 SQL + 真实事务），
     * 不是 mock；失败由数据库产生，Spring 翻译为 {@link DataIntegrityViolationException}。
     */
    static class RefWriteFailingStore extends JdbcApplicationMaterialRepository {

        private final JdbcTemplate jdbc;

        RefWriteFailingStore(JdbcTemplate jdbc, Clock clock) {
            super(jdbc, clock);
            this.jdbc = jdbc;
        }

        @Override
        @Transactional(rollbackFor = Exception.class)
        public List<GenerationClaimRef> save(
                long userId, long applicationVersionId,
                List<GenerationClaimRefRepository.NewRef> newRefs) {
            jdbc.update("INSERT INTO generation_claim_refs "
                            + "(user_id, application_version_id, bullet_index, claim_id, "
                            + "evidence_id, claim_role) VALUES (?, ?, 0, ?, NULL, 'primary')",
                    userId, applicationVersionId, "c_e10b_missing_" + TAG);
            return super.save(userId, applicationVersionId, newRefs);
        }
    }

    @Configuration
    @EnableTransactionManagement
    static class JdbcWiring {

        @Bean
        DataSource dataSource() {
            if (!TestDatabases.configured()) {
                // 未配置测试库：返回不设 URL 的惰性数据源，仅用于"无库装配"用例；
                // 任何取连接都会失败，DB 用例由 assumeTrue(seeded) 记为 SKIPPED。
                return new org.springframework.jdbc.datasource.DriverManagerDataSource();
            }
            return TestDatabases.dataSource();
        }

        @Bean
        JdbcTemplate jdbcTemplate(DataSource dataSource) {
            return new JdbcTemplate(dataSource);
        }

        @Bean
        PlatformTransactionManager transactionManager(DataSource dataSource) {
            return new DataSourceTransactionManager(dataSource);
        }

        @Bean
        JdbcUserRepository userRepository(JdbcTemplate jdbc) {
            return new JdbcUserRepository(jdbc);
        }

        @Bean
        ResumeRepository resumeRepository(JdbcTemplate jdbc) {
            return new JdbcResumeRepository(jdbc);
        }

        @Bean
        ResumeVersionRepository resumeVersionRepository(JdbcTemplate jdbc) {
            return new JdbcResumeVersionRepository(jdbc, JsonMapper.builder().build());
        }

        @Bean
        JobRepository jobRepository(JdbcTemplate jdbc) {
            return new JdbcJobRepository(jdbc);
        }

        @Bean
        JobMatchRepository jobMatchRepository(JdbcTemplate jdbc) {
            return new JdbcJobMatchRepository(jdbc);
        }

        @Bean
        ClaimRepository claimRepository(JdbcTemplate jdbc) {
            return new JdbcClaimRepository(jdbc);
        }

        @Bean
        ClaimEvidenceRepository claimEvidenceRepository(JdbcTemplate jdbc) {
            return new JdbcClaimEvidenceRepository(jdbc, JsonMapper.builder().build());
        }

        @Bean
        ClaimAuditLog claimAuditLog() {
            return new InMemoryClaimAuditLog();
        }

        @Bean
        ClaimFamilyIdentityRegistry claimFamilyIdentityRegistry() {
            return new ConfiguredClaimFamilyIdentityRegistry(List.of());
        }

        @Bean
        ClaimService claimService(
                ClaimRepository claims, ClaimEvidenceRepository evidence,
                ClaimAuditLog auditLog, ClaimFamilyIdentityRegistry identityRegistry) {
            return new ClaimService(claims, evidence, auditLog, identityRegistry,
                    Clock.systemUTC());
        }

        @Bean
        ScriptedGenerator scriptedGenerator() {
            return new ScriptedGenerator();
        }

        @Bean
        ApplicationRepository applicationRepository(JdbcTemplate jdbc) {
            return new JdbcApplicationRepository(jdbc);
        }

        @Bean(name = "applicationMaterialRepository")
        ApplicationMaterialRepository applicationMaterialRepository(JdbcTemplate jdbc) {
            return new JdbcApplicationMaterialRepository(jdbc, Clock.systemUTC());
        }

        @Bean(name = "refWriteFailingMaterialRepository")
        ApplicationMaterialRepository refWriteFailingMaterialRepository(JdbcTemplate jdbc) {
            return new RefWriteFailingStore(jdbc, Clock.systemUTC());
        }

        @Bean(name = "materialGenerationService")
        MaterialGenerationService materialGenerationService(
                ApplicationRepository applications, JobRepository jobs,
                ResumeVersionRepository resumeVersions, JobMatchRepository jobMatches,
                ClaimService claimService,
                @org.springframework.beans.factory.annotation.Qualifier(
                        "applicationMaterialRepository") ApplicationMaterialRepository store,
                ScriptedGenerator generator,
                PlatformTransactionManager transactionManager) {
            return new MaterialGenerationService(applications, jobs, resumeVersions, jobMatches,
                    claimService, store, generator, new MaterialContentAssembler(),
                    new TransactionTemplate(transactionManager));
        }

        @Bean(name = "refWriteFailingGenerationService")
        MaterialGenerationService refWriteFailingGenerationService(
                ApplicationRepository applications, JobRepository jobs,
                ResumeVersionRepository resumeVersions, JobMatchRepository jobMatches,
                ClaimService claimService,
                @org.springframework.beans.factory.annotation.Qualifier(
                        "refWriteFailingMaterialRepository") ApplicationMaterialRepository store,
                ScriptedGenerator generator,
                PlatformTransactionManager transactionManager) {
            return new MaterialGenerationService(applications, jobs, resumeVersions, jobMatches,
                    claimService, store, generator, new MaterialContentAssembler(),
                    new TransactionTemplate(transactionManager));
        }
    }
}
