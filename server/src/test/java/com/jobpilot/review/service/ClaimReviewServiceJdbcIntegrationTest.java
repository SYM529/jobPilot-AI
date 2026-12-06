package com.jobpilot.review.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.stream.IntStream;

import org.assertj.core.api.ThrowableAssert.ThrowingCallable;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIf;
import org.springframework.aop.support.AopUtils;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.ApplicationContext;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.JdbcTemplate;

import com.jobpilot.application.domain.ApplicationEnums;
import com.jobpilot.application.domain.ApplicationStatus;
import com.jobpilot.application.domain.ApplicationVersion;
import com.jobpilot.application.domain.ApplicationVersionCause;
import com.jobpilot.application.domain.ApplicationVersionKind;
import com.jobpilot.application.domain.GenerationClaimRefRole;
import com.jobpilot.application.repository.ApplicationMaterialRepository;
import com.jobpilot.application.repository.ApplicationRepository;
import com.jobpilot.application.repository.GenerationClaimRefRepository;
import com.jobpilot.claim.domain.ClaimIds;
import com.jobpilot.claim.domain.ClaimSourceType;
import com.jobpilot.claim.domain.ClaimType;
import com.jobpilot.claim.domain.ClaimVerificationStatus;
import com.jobpilot.claim.repository.ClaimRepository;
import com.jobpilot.common.api.ApiErrorCode;
import com.jobpilot.common.exception.BusinessException;
import com.jobpilot.job.domain.JobLifecycleStatus;
import com.jobpilot.job.repository.JobRepository;
import com.jobpilot.review.domain.ClaimReviewRecord;
import com.jobpilot.review.domain.ClaimReviewStatus;
import com.jobpilot.review.domain.ClaimReviewTask;
import com.jobpilot.review.repository.ClaimReviewRepository;
import com.jobpilot.testsupport.TestDatabases;
import com.jobpilot.user.repository.UserRepository;

/**
 * {@link ClaimReviewService} 的真实 MySQL 集成测试（E.20-M）。
 *
 * <h2>与 E.20-K-R1 的分工（不重复做仓储测试）</h2>
 * <p>K-R1 验证的是 {@code ClaimReviewJdbcRepository} 的 SQL 与条件更新；本类验证的是
 * <b>Service 层</b>：跨仓储的业务校验、状态机、revision 推导、错误码映射，
 * 以及"Service 调用的仓储 Bean 是 Spring 事务代理"这一事实。
 *
 * <h2>为什么必须走 Spring 上下文</h2>
 * <p>{@code @Transactional} 只对<b>被代理的 Bean</b>生效。若像仓储测试那样
 * {@code new ClaimReviewJdbcRepository(...)} 手工构造，{@code submit} 的两条语句会各自自动提交，
 * 回滚用例将毫无意义（"测了个假的"）。本类因此用 {@code @SpringBootTest(NONE)} 加载
 * 生产装配（{@link com.jobpilot.review.config.ReviewConfiguration}）：
 * <ul>
 *   <li>{@code app.persistence.mode=jdbc} → 只装配 JDBC 实现，内存实现不存在；</li>
 *   <li>{@code spring.flyway.enabled=false} → 自动配置整体不生效，启动不迁移；</li>
 *   <li>上下文加载即执行 {@code DatabaseVersionGuard}（真实 MySQL 版本/时区门禁）。</li>
 * </ul>
 *
 * <h2>连接目标（不依赖默认值）</h2>
 * <p>宿主端口 3308 / 库 {@code jobpilot_test} / 实例 UUID 由环境变量给出，
 * 并在 {@link #assertOnTestInstance()} 中<b>用一条 SQL 回查</b>
 * （{@code DATABASE()}、{@code @@server_uuid}、{@code @@port}）后才开始写数据。
 * 不可达时整类 SKIPPED；{@code DB_PORT} 缺失时 fail-closed 抛异常（{@link TestDatabases} 的既有语义）。
 *
 * <h2>数据隔离与清理</h2>
 * <p>RUN_ID = 时间戳 + 随机段，命名空间 {@code e20m-<RUN_ID>}；每个测试方法自建用户，
 * 父数据全部由真实 JDBC 仓储创建（id 由数据库生成）。{@code @AfterEach} 按
 * records → tasks → refs → versions → applications → jobs → claims → users 逆序定向删除，
 * 每条核对 {@code user_id} 与影响行数，最后核对本轮 RUN_ID 残留为 0。
 */
@SpringBootTest(
        webEnvironment = SpringBootTest.WebEnvironment.NONE,
        properties = {
            "app.persistence.mode=jdbc",
            "spring.flyway.enabled=false"
        })
@EnabledIf(
        value = "databaseReachable",
        disabledReason = "NOT_RUN/BLOCKED：本类需要真实数据库（127.0.0.1:3308 / jobpilot_test / V19）")
class ClaimReviewServiceJdbcIntegrationTest {

    /** 本轮唯一标识：秒级精度 + 随机段，避免与并发/历史运行撞车。 */
    private static final String RUN_ID = DateTimeFormatter.ofPattern("yyyyMMddHHmmss")
            .withZone(ZoneOffset.UTC).format(Instant.now())
            + "-" + UUID.randomUUID().toString().substring(0, 6);

    @Autowired
    private ClaimReviewService service;

    @Autowired
    private ClaimReviewRepository reviews;

    @Autowired
    private ApplicationMaterialRepository materials;

    @Autowired
    private ApplicationRepository applications;

    @Autowired
    private ClaimRepository claims;

    @Autowired
    private JobRepository jobs;

    @Autowired
    private UserRepository users;

    @Autowired
    private JdbcTemplate jdbc;

    @Autowired
    private ApplicationContext context;

    // ---- 本轮创建清单：清理只认这些精确键 ----
    private final List<Long> createdUserIds = new ArrayList<>();
    private final List<Key> createdTasks = new ArrayList<>();
    private final List<VersionKey> createdVersions = new ArrayList<>();
    private final List<Key> createdApplications = new ArrayList<>();
    private final List<Key> createdJobs = new ArrayList<>();
    private final List<ClaimKey> createdClaims = new ArrayList<>();

    /** 类级开关：配置合法但实例不可达 → 跳过；DB_PORT 缺失 → TestDatabases 自己 fail-closed。 */
    static boolean databaseReachable() {
        return TestDatabases.reachable();
    }

    @BeforeEach
    void assertOnTestInstance() {
        // 4.3：不依赖默认值——回查实际连接目标后才允许任何写入
        Map<String, Object> fingerprint = jdbc.queryForMap(
                "SELECT DATABASE() AS db, @@server_uuid AS uuid, @@port AS port");
        assertThat(fingerprint.get("db")).isEqualTo("jobpilot_test");
        assertThat(fingerprint.get("uuid")).isEqualTo(System.getenv("TEST_DB_SERVER_UUID"));
        assertThat(((Number) fingerprint.get("port")).intValue()).isEqualTo(3306);

        // 4.2：Flyway 自动配置必须真的不生效（不是"版本刚好是 V19"）
        assertThat(context.getBeanNamesForType(Flyway.class)).isEmpty();

        // 事务代理：没有代理就没有回滚语义，M-3 将失去意义
        assertThat(AopUtils.isAopProxy(reviews)).as("ClaimReviewRepository 必须是 Spring 代理").isTrue();
        assertThat(AopUtils.isAopProxy(service)).as("ClaimReviewService 是普通 Bean（无 @Transactional）").isFalse();
    }

    /**
     * 逆序定向清理（§6.3）：只按本轮清单的精确键删除，每条核对 user_id 与影响行数；
     * 任何预期不符 → 列出残留并失败，<b>不扩大删除范围</b>。
     */
    @AfterEach
    void tearDown() {
        if (createdUserIds.isEmpty()) {
            return;
        }
        List<String> problems = new ArrayList<>();

        for (Key task : createdTasks) {
            jdbc.update("DELETE FROM claim_review_records WHERE task_id = ? AND user_id = ?",
                    task.id(), task.userId());
        }
        for (Key task : createdTasks) {
            int rows = jdbc.update("DELETE FROM claim_review_tasks WHERE id = ? AND user_id = ?",
                    task.id(), task.userId());
            if (rows != 1) {
                problems.add("task id=" + task.id() + " 删除行数=" + rows + "（预期 1）");
            }
        }
        for (VersionKey version : createdVersions) {
            jdbc.update("DELETE FROM generation_claim_refs "
                    + "WHERE user_id = ? AND application_version_id = ?",
                    version.userId(), version.versionId());
        }
        for (VersionKey version : createdVersions) {
            int rows = jdbc.update("DELETE FROM application_versions "
                    + "WHERE id = ? AND user_id = ? AND application_id = ?",
                    version.versionId(), version.userId(), version.applicationId());
            if (rows != 1) {
                problems.add("version id=" + version.versionId() + " 删除行数=" + rows + "（预期 1）");
            }
        }
        for (Key application : createdApplications) {
            int rows = jdbc.update("DELETE FROM applications WHERE id = ? AND user_id = ?",
                    application.id(), application.userId());
            if (rows != 1) {
                problems.add("application id=" + application.id() + " 删除行数=" + rows + "（预期 1）");
            }
        }
        for (Key job : createdJobs) {
            int rows = jdbc.update("DELETE FROM jobs WHERE id = ? AND user_id = ?",
                    job.id(), job.userId());
            if (rows != 1) {
                problems.add("job id=" + job.id() + " 删除行数=" + rows + "（预期 1）");
            }
        }
        for (ClaimKey claim : createdClaims) {
            int rows = jdbc.update("DELETE FROM claims WHERE user_id = ? AND claim_id = ?",
                    claim.userId(), claim.claimId());
            if (rows != 1) {
                problems.add("claim " + claim.claimId() + " 删除行数=" + rows + "（预期 1）");
            }
        }
        for (long userId : createdUserIds) {
            int rows = jdbc.update("DELETE FROM users WHERE id = ?", userId);
            if (rows != 1) {
                problems.add("user id=" + userId + " 删除行数=" + rows + "（预期 1）");
            }
        }

        // 逐表核对本轮 RUN_ID 残留（不是全表计数，只认本轮命名空间）
        String like = "%e20m-" + RUN_ID + "%";
        Integer residue = jdbc.queryForObject(
                "SELECT (SELECT COUNT(*) FROM claim_review_tasks "
                        + " WHERE claim_family_id LIKE ? OR referenced_claim_id LIKE ?) "
                        + " + (SELECT COUNT(*) FROM claims "
                        + " WHERE claim_family_id LIKE ? OR claim_id LIKE ?) "
                        + " + (SELECT COUNT(*) FROM users WHERE email LIKE ?)",
                Integer.class, like, like, like, like, "e20m-" + RUN_ID + "-%");
        if (residue != null && residue != 0) {
            problems.add("本轮 RUN_ID 残留行数=" + residue + "（预期 0）");
        }

        createdUserIds.clear();
        createdTasks.clear();
        createdVersions.clear();
        createdApplications.clear();
        createdJobs.clear();
        createdClaims.clear();

        if (!problems.isEmpty()) {
            throw new AssertionError("定向清理未按预期完成（残留已列出，不扩大删除范围）："
                    + String.join("；", problems));
        }
    }

    // ==================================================================
    // M-1 正常业务流程
    // ==================================================================

    @Test
    @DisplayName("M-1 create → 落库 → detail → submit：返回值与数据库双向一致")
    void m1_createSubmitAndReadBack() {
        Fixture fixture = seedReviewable("m1");
        ClaimReviewTask task = create(fixture.userId(), fixture.command());

        assertThat(task.id()).isPositive();
        assertThat(task.userId()).isEqualTo(fixture.userId());
        assertThat(task.status()).isEqualTo(ClaimReviewStatus.PENDING);
        assertThat(task.revision()).isZero();
        assertThat(task.claimVersionNo()).isEqualTo(1);
        assertThat(task.materialVersionNo()).isEqualTo(fixture.version().versionNo());
        assertThat(task.reviewedAt()).isNull();
        assertThat(task.note()).isNull();

        // 数据库实际持久化结果（不经 Service 返回值）
        Map<String, Object> row = taskRow(task.id(), fixture.userId());
        assertThat(row.get("claim_family_id")).isEqualTo(fixture.familyId());
        assertThat(row.get("referenced_claim_id")).isEqualTo(fixture.claimId());
        assertThat(((Number) row.get("referenced_claim_version_no")).intValue()).isEqualTo(1);
        assertThat(((Number) row.get("application_id")).longValue()).isEqualTo(fixture.applicationId());
        assertThat(((Number) row.get("application_version_id")).longValue())
                .isEqualTo(fixture.version().id());
        assertThat(((Number) row.get("material_version_no")).intValue())
                .isEqualTo(fixture.version().versionNo());
        assertThat(row.get("status")).isEqualTo("pending");
        assertThat(((Number) row.get("revision")).intValue()).isZero();
        assertThat(row.get("reviewed_by")).isNull();

        // 详情：族最新版本由服务端权威口径给出（单版本族 = 1）
        ClaimReviewService.TaskDetail detail = service.detail(fixture.userId(), task.id());
        assertThat(detail.task().id()).isEqualTo(task.id());
        assertThat(detail.records()).isEmpty();
        assertThat(detail.familyLatestVersionNo()).isEqualTo(1);

        // 提交结论：note 去空白、reviewedBy 服务端写入、revision=1
        ClaimReviewService.TaskDetail submitted = service.submit(
                fixture.userId(), task.id(), ClaimReviewStatus.REVIEWED, "  已核对，无需改动  ");
        assertThat(submitted.task().status()).isEqualTo(ClaimReviewStatus.REVIEWED);
        assertThat(submitted.task().revision()).isEqualTo(1);
        assertThat(submitted.task().note()).isEqualTo("已核对，无需改动");
        assertThat(submitted.task().reviewedBy()).isEqualTo(fixture.userId());
        assertThat(submitted.task().reviewedAt()).isNotNull();
        assertThat(submitted.records()).hasSize(1);
        assertThat(submitted.records().get(0).revision()).isEqualTo(1);

        // 数据库再次核对：任务已推进，历史恰好一条
        Map<String, Object> after = taskRow(task.id(), fixture.userId());
        assertThat(after.get("status")).isEqualTo("reviewed");
        assertThat(((Number) after.get("revision")).intValue()).isEqualTo(1);
        assertThat(((Number) after.get("reviewed_by")).longValue()).isEqualTo(fixture.userId());
        assertThat(after.get("note")).isEqualTo("已核对，无需改动");
        List<Map<String, Object>> recordRows = recordRows(task.id(), fixture.userId());
        assertThat(recordRows).hasSize(1);
        assertThat(recordRows.get(0).get("status")).isEqualTo("reviewed");
        assertThat(((Number) recordRows.get(0).get("revision")).intValue()).isEqualTo(1);

        // 仓储读回与 Service 返回一致
        ClaimReviewTask readBack = reviews.findByIdAndUserId(task.id(), fixture.userId()).orElseThrow();
        assertThat(readBack.revision()).isEqualTo(1);
        assertThat(readBack.status()).isEqualTo(ClaimReviewStatus.REVIEWED);
        assertThat(reviews.findRecords(fixture.userId(), task.id())).hasSize(1);
    }

    // ==================================================================
    // M-2 业务校验与拒绝路径
    // ==================================================================

    @Test
    @DisplayName("M-2a 重复发起同一目标 → 40912（真实 uk_review_active），且只落一行")
    void m2_duplicateOpenRejectedByRealUniqueIndex() {
        Fixture fixture = seedReviewable("m2a");
        create(fixture.userId(), fixture.command());

        assertBusinessError(() -> service.create(fixture.userId(), fixture.command()),
                ApiErrorCode.CLAIM_REVIEW_ALREADY_OPEN);

        Integer count = jdbc.queryForObject(
                "SELECT COUNT(*) FROM claim_review_tasks WHERE user_id = ? AND claim_family_id = ?",
                Integer.class, fixture.userId(), fixture.familyId());
        assertThat(count).isEqualTo(1);
    }

    @Test
    @DisplayName("M-2b claimId 不属于声明的族 → 40001，不建任务")
    void m2_claimFamilyMismatchRejected() {
        Fixture fixture = seedReviewable("m2b");

        assertBusinessError(() -> service.create(fixture.userId(),
                new ClaimReviewService.CreateCommand("fam-e20m-" + RUN_ID + "-other",
                        fixture.claimId(), fixture.applicationId(), fixture.version().id())),
                ApiErrorCode.INVALID_ARGUMENT);

        assertThat(taskCount(fixture.userId())).isZero();
    }

    @Test
    @DisplayName("M-2c 材料版本未引用该事实 → 40001，不建任务")
    void m2_versionDoesNotCiteClaimRejected() {
        Fixture fixture = seedReviewable("m2c");
        long otherApplicationId = seedApplication(fixture.userId(), "m2c-nocite");
        ApplicationVersion otherVersion = materials.appendVersion(fixture.userId(), otherApplicationId,
                ApplicationVersionKind.RESUME, "没有引用的正文", ApplicationVersionCause.CREATE,
                "tpl-e20m");
        createdVersions.add(new VersionKey(fixture.userId(), otherApplicationId, otherVersion.id()));

        assertBusinessError(() -> service.create(fixture.userId(),
                new ClaimReviewService.CreateCommand(fixture.familyId(), fixture.claimId(),
                        otherApplicationId, otherVersion.id())),
                ApiErrorCode.INVALID_ARGUMENT);

        assertThat(taskCount(fixture.userId())).isZero();
    }

    @Test
    @DisplayName("M-2d 提交 pending 不是结论 → 40001，零记录、任务原状")
    void m2_submitPendingRejected() {
        Fixture fixture = seedReviewable("m2d");
        ClaimReviewTask task = create(fixture.userId(), fixture.command());

        assertBusinessError(() -> service.submit(
                fixture.userId(), task.id(), ClaimReviewStatus.PENDING, "x"),
                ApiErrorCode.INVALID_ARGUMENT);

        assertThat(recordRows(task.id(), fixture.userId())).isEmpty();
        Map<String, Object> row = taskRow(task.id(), fixture.userId());
        assertThat(((Number) row.get("revision")).intValue()).isZero();
        assertThat(row.get("status")).isEqualTo("pending");
    }

    @Test
    @DisplayName("M-2e 复核说明超长 → 40001，不写半条记录")
    void m2_noteTooLongRejected() {
        Fixture fixture = seedReviewable("m2e");
        ClaimReviewTask task = create(fixture.userId(), fixture.command());

        assertBusinessError(() -> service.submit(fixture.userId(), task.id(),
                ClaimReviewStatus.REVIEWED, "x".repeat(ClaimReviewTask.MAX_NOTE_LENGTH + 1)),
                ApiErrorCode.INVALID_ARGUMENT);

        assertThat(recordRows(task.id(), fixture.userId())).isEmpty();
        assertThat(((Number) taskRow(task.id(), fixture.userId()).get("revision")).intValue()).isZero();
    }

    @Test
    @DisplayName("M-2f 跨用户提交/查询 → 40412；对方那条任务一个字节都没变")
    void m2_crossUserSubmitAndDetailRejected() {
        Fixture owner = seedReviewable("m2f-a");
        long otherUserId = seedUser("m2f-b");
        ClaimReviewTask task = create(owner.userId(), owner.command());

        assertBusinessError(() -> service.submit(otherUserId, task.id(),
                ClaimReviewStatus.REVIEWED, "越权"), ApiErrorCode.CLAIM_REVIEW_NOT_FOUND);
        assertBusinessError(() -> service.detail(otherUserId, task.id()),
                ApiErrorCode.CLAIM_REVIEW_NOT_FOUND);

        assertThat(recordRows(task.id(), owner.userId())).isEmpty();
        Map<String, Object> row = taskRow(task.id(), owner.userId());
        assertThat(((Number) row.get("revision")).intValue()).isZero();
        assertThat(row.get("status")).isEqualTo("pending");
        assertThat(row.get("reviewed_by")).isNull();
    }

    // ==================================================================
    // M-3 事务回滚（真实 @Transactional 代理 + 真实唯一键）
    // ==================================================================

    @Test
    @DisplayName("M-3 任务已更新但历史插入撞 uk_record_task_revision → 整笔回滚，任务 revision 不变")
    void m3_failedRecordInsertRollsBackTaskUpdate() {
        Fixture fixture = seedReviewable("m3");
        ClaimReviewTask task = create(fixture.userId(), fixture.command());

        // 模拟"并发写者已写入 revision=1 的历史"（正是代码注释里 uk_record_task_revision 兜底的那一幕）
        jdbc.update("INSERT INTO claim_review_records "
                        + "(task_id, user_id, revision, status, note, reviewed_by) "
                        + "VALUES (?, ?, ?, ?, ?, ?)",
                task.id(), fixture.userId(), 1, "reviewed", "模拟并发写者", fixture.userId());

        // 前置状态：任务仍是 pending/rev0，历史里只有那条模拟记录
        assertThat(((Number) taskRow(task.id(), fixture.userId()).get("revision")).intValue()).isZero();
        assertThat(recordRows(task.id(), fixture.userId())).hasSize(1);

        // 服务层提交：条件更新（0→1）会先成功，随后记录插入撞唯一键
        // 能走到 INSERT 就说明 UPDATE 影响 1 行（否则代码会提前 return empty），
        // 因此这里同时验证了"先更新后插入"的语句顺序。
        assertThatThrownBy(() -> service.submit(fixture.userId(), task.id(),
                ClaimReviewStatus.REVIEWED, "回滚测试"))
                .isInstanceOf(DuplicateKeyException.class);

        // 回滚证据：任务回到 pending/rev0，且没有新增"回滚测试"记录
        Map<String, Object> after = taskRow(task.id(), fixture.userId());
        assertThat(((Number) after.get("revision")).intValue()).isZero();
        assertThat(after.get("status")).isEqualTo("pending");
        assertThat(after.get("reviewed_by")).isNull();
        assertThat(after.get("note")).isNull();
        List<Map<String, Object>> records = recordRows(task.id(), fixture.userId());
        assertThat(records).hasSize(1);
        assertThat(records.get(0).get("note")).isEqualTo("模拟并发写者");
        assertThat(records).extracting(row -> row.get("note")).doesNotContain("回滚测试");
    }

    // ==================================================================
    // M-4 并发提交与 revision 契约
    // ==================================================================

    @Test
    @DisplayName("M-4 六线程并发 submit：成功数=记录数=revision，失败只可能是 40906")
    void m4_concurrentSubmitKeepsRevisionConsistent() throws Exception {
        Fixture fixture = seedReviewable("m4");
        ClaimReviewTask task = create(fixture.userId(), fixture.command());

        int threads = 6;
        ExecutorService pool = Executors.newFixedThreadPool(threads);
        CountDownLatch gate = new CountDownLatch(1);
        List<Future<String>> futures = new ArrayList<>();
        try {
            for (int index = 0; index < threads; index++) {
                final int seq = index;
                Callable<String> job = () -> {
                    gate.await(10, TimeUnit.SECONDS);
                    try {
                        service.submit(fixture.userId(), task.id(),
                                ClaimReviewStatus.REVIEWED, "并发-" + seq);
                        return "OK";
                    } catch (BusinessException ex) {
                        return ex.errorCode().name();
                    }
                };
                futures.add(pool.submit(job));
            }
            gate.countDown();
            List<String> results = new ArrayList<>();
            for (Future<String> future : futures) {
                results.add(future.get(30, TimeUnit.SECONDS));
            }

            long succeeded = results.stream().filter("OK"::equals).count();
            assertThat(succeeded).isGreaterThanOrEqualTo(1);
            assertThat(results).allSatisfy(result ->
                    assertThat(result).isIn("OK", ApiErrorCode.CLAIM_STATE_CONFLICT.name()));

            ClaimReviewService.TaskDetail detail = service.detail(fixture.userId(), task.id());
            int recordCount = detail.records().size();
            assertThat(recordCount).isEqualTo((int) succeeded);
            assertThat(detail.task().revision()).isEqualTo(recordCount);
            assertThat(detail.records()).extracting(ClaimReviewRecord::revision)
                    .containsExactlyElementsOf(
                            IntStream.rangeClosed(1, recordCount).boxed().toList());

            // 数据库侧：记录行数、revision 唯一性、任务 revision 三者一致
            Integer dbRows = jdbc.queryForObject(
                    "SELECT COUNT(*) FROM claim_review_records WHERE task_id = ? AND user_id = ?",
                    Integer.class, task.id(), fixture.userId());
            Integer distinctRevisions = jdbc.queryForObject(
                    "SELECT COUNT(DISTINCT revision) FROM claim_review_records "
                            + "WHERE task_id = ? AND user_id = ?",
                    Integer.class, task.id(), fixture.userId());
            assertThat(dbRows).isEqualTo(recordCount);
            assertThat(distinctRevisions).isEqualTo(recordCount);
            assertThat(((Number) taskRow(task.id(), fixture.userId()).get("revision")).intValue())
                    .isEqualTo(recordCount);
        } finally {
            pool.shutdownNow();
        }
    }

    // ==================================================================
    // M-5 多租户隔离
    // ==================================================================

    @Test
    @DisplayName("M-5 两个用户：A 读不到/改不了 B 的任务，B 的数据不受影响")
    void m5_tenantIsolation() {
        Fixture owner = seedReviewable("m5-a");
        Fixture other = seedReviewable("m5-b");

        ClaimReviewTask ownerTask = create(owner.userId(), owner.command());
        ClaimReviewTask otherTask = create(other.userId(), other.command());

        // A 读 B 的任务 / A 提交 B 的任务 → 一律 40412
        assertBusinessError(() -> service.detail(owner.userId(), otherTask.id()),
                ApiErrorCode.CLAIM_REVIEW_NOT_FOUND);
        assertBusinessError(() -> service.submit(owner.userId(), otherTask.id(),
                ClaimReviewStatus.REVIEWED, "越权"), ApiErrorCode.CLAIM_REVIEW_NOT_FOUND);

        // 列表与计数不泄露
        ClaimReviewService.Page ownerPage = service.list(owner.userId(), null, 1, 20);
        assertThat(ownerPage.items()).extracting(ClaimReviewTask::id).containsExactly(ownerTask.id());
        assertThat(ownerPage.total()).isEqualTo(1);
        assertThat(service.countsForFamily(owner.userId(), other.familyId()).pending()).isZero();

        // A 用 B 的申请发起复核 → 40409（A 自己那份同名事实存在，故走到申请校验这一步）
        seedClaimCopy(owner.userId(), other.familyId(), other.claimId());
        assertBusinessError(() -> service.create(owner.userId(),
                new ClaimReviewService.CreateCommand(other.familyId(), other.claimId(),
                        other.applicationId(), other.version().id())),
                ApiErrorCode.APPLICATION_NOT_FOUND);

        // B 的任务完全没被动过
        Map<String, Object> otherRow = taskRow(otherTask.id(), other.userId());
        assertThat(((Number) otherRow.get("revision")).intValue()).isZero();
        assertThat(otherRow.get("status")).isEqualTo("pending");
        assertThat(recordRows(otherTask.id(), other.userId())).isEmpty();
        assertThat(service.list(other.userId(), null, 1, 20).total()).isEqualTo(1);
    }

    // ==================================================================
    // M-6 终态与再次发起
    // ==================================================================

    @Test
    @DisplayName("M-6 终态后重复提交=追加；终态后允许新一轮（uk_review_active 自动释放）")
    void m6_resubmitAndNewRoundAfterTerminal() {
        Fixture fixture = seedReviewable("m6");
        ClaimReviewTask first = create(fixture.userId(), fixture.command());

        ClaimReviewService.TaskDetail r1 = service.submit(fixture.userId(), first.id(),
                ClaimReviewStatus.REVIEWED, "第一次");
        ClaimReviewService.TaskDetail r2 = service.submit(fixture.userId(), first.id(),
                ClaimReviewStatus.NEEDS_UPDATE, "第二次");
        assertThat(r1.task().revision()).isEqualTo(1);
        assertThat(r2.task().revision()).isEqualTo(2);
        assertThat(r2.records()).extracting(ClaimReviewRecord::revision).containsExactly(1, 2);
        assertThat(recordRows(first.id(), fixture.userId())).hasSize(2);

        // 终态（needs_update）不是 pending → 生成列 active_family 为 NULL → 唯一索引名额已释放
        ClaimReviewTask second = create(fixture.userId(), fixture.command());
        assertThat(second.id()).isNotEqualTo(first.id());
        assertThat(second.revision()).isZero();
        assertThat(second.status()).isEqualTo(ClaimReviewStatus.PENDING);

        // 第一轮保持不变
        Map<String, Object> firstRow = taskRow(first.id(), fixture.userId());
        assertThat(((Number) firstRow.get("revision")).intValue()).isEqualTo(2);
        assertThat(firstRow.get("status")).isEqualTo("needs_update");
        assertThat(recordRows(first.id(), fixture.userId())).hasSize(2);

        // 新一轮仍是 pending → 再次重复发起回到 40912
        assertBusinessError(() -> service.create(fixture.userId(), fixture.command()),
                ApiErrorCode.CLAIM_REVIEW_ALREADY_OPEN);
        assertThat(taskCount(fixture.userId())).isEqualTo(2);
    }

    // ==================================================================
    // 种子与查询辅助
    // ==================================================================

    private long seedUser(String suffix) {
        var user = users.insert("e20m-" + RUN_ID + "-" + suffix + "@example.test",
                "E20M " + RUN_ID + " " + suffix,
                // 本测试不做认证，password_hash 仅需满足 NOT NULL；非真实凭据
                "e20m-test-placeholder-not-a-credential");
        createdUserIds.add(user.id());
        return user.id();
    }

    /** 一套完整可复核的前置数据：用户 + 事实族 + 申请 + 材料版本 + 引用。 */
    private Fixture seedReviewable(String suffix) {
        long userId = seedUser(suffix);
        String familyId = "fam-e20m-" + RUN_ID + "-" + suffix;
        String claimId = "clm-e20m-" + RUN_ID + "-" + suffix;
        seedClaimCopy(userId, familyId, claimId);

        long applicationId = seedApplication(userId, suffix);
        ApplicationVersion version = materials.appendVersion(userId, applicationId,
                ApplicationVersionKind.RESUME, "材料正文 " + suffix,
                ApplicationVersionCause.CREATE, "tpl-e20m");
        createdVersions.add(new VersionKey(userId, applicationId, version.id()));
        materials.save(userId, version.id(), List.of(
                new GenerationClaimRefRepository.NewRef(0, claimId, null,
                        GenerationClaimRefRole.PRIMARY)));

        return new Fixture(userId, familyId, claimId, applicationId, version);
    }

    private void seedClaimCopy(long userId, String familyId, String claimId) {
        String text = "事实 " + claimId;
        claims.insert(new ClaimRepository.NewClaim(userId, familyId, claimId, 1,
                ClaimType.SKILL, text, ClaimIds.sha256Hex(text), ClaimSourceType.USER_PROVIDED,
                ClaimVerificationStatus.VERIFIED, null, null));
        createdClaims.add(new ClaimKey(userId, claimId));
    }

    private long seedApplication(long userId, String suffix) {
        long jobId = jobs.insert(new JobRepository.NewJob(userId, "manual", null,
                "dk-e20m-" + RUN_ID + "-" + suffix, "职位-" + suffix,
                "示例科技", "示例科技", "重庆", null, "JD",
                ClaimIds.sha256Hex("JD" + suffix), JobLifecycleStatus.ACTIVE, null)).id();
        createdJobs.add(new Key(userId, jobId));

        long applicationId = applications.insert(new ApplicationRepository.NewApplication(
                userId, jobId, null, ApplicationStatus.DRAFTED,
                ApplicationEnums.Source.MANUAL, null)).id();
        createdApplications.add(new Key(userId, applicationId));
        return applicationId;
    }

    /** 通过 Service 创建任务并登记清理键。 */
    private ClaimReviewTask create(long userId, ClaimReviewService.CreateCommand command) {
        ClaimReviewTask task = service.create(userId, command);
        createdTasks.add(new Key(userId, task.id()));
        return task;
    }

    private Map<String, Object> taskRow(long taskId, long userId) {
        return jdbc.queryForMap("SELECT user_id, claim_family_id, referenced_claim_id, "
                + "referenced_claim_version_no, application_id, application_version_id, "
                + "material_version_no, status, note, reviewed_by, revision "
                + "FROM claim_review_tasks WHERE id = ? AND user_id = ?", taskId, userId);
    }

    private List<Map<String, Object>> recordRows(long taskId, long userId) {
        return jdbc.queryForList("SELECT revision, status, note, reviewed_by "
                + "FROM claim_review_records WHERE task_id = ? AND user_id = ? ORDER BY id",
                taskId, userId);
    }

    private int taskCount(long userId) {
        Integer count = jdbc.queryForObject(
                "SELECT COUNT(*) FROM claim_review_tasks WHERE user_id = ?", Integer.class, userId);
        return count == null ? 0 : count;
    }

    private static void assertBusinessError(ThrowingCallable call, ApiErrorCode expected) {
        assertThatThrownBy(call)
                .isInstanceOf(BusinessException.class)
                .extracting(ex -> ((BusinessException) ex).errorCode())
                .isEqualTo(expected);
    }

    private record Fixture(long userId, String familyId, String claimId, long applicationId,
            ApplicationVersion version) {

        ClaimReviewService.CreateCommand command() {
            return new ClaimReviewService.CreateCommand(familyId, claimId, applicationId, version.id());
        }
    }

    private record Key(long userId, long id) {
    }

    private record VersionKey(long userId, long applicationId, long versionId) {
    }

    private record ClaimKey(long userId, String claimId) {
    }
}
