package com.jobpilot.review.repository;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;

import com.jobpilot.application.domain.ApplicationEnums;
import com.jobpilot.application.domain.ApplicationStatus;
import com.jobpilot.application.domain.ApplicationVersion;
import com.jobpilot.application.domain.ApplicationVersionCause;
import com.jobpilot.application.domain.ApplicationVersionKind;
import com.jobpilot.application.repository.ApplicationRepository;
import com.jobpilot.application.repository.ApplicationVersionRepository;
import com.jobpilot.application.repository.JdbcApplicationRepository;
import com.jobpilot.application.repository.JdbcApplicationVersionRepository;
import com.jobpilot.claim.domain.ClaimIds;
import com.jobpilot.claim.domain.ClaimSourceType;
import com.jobpilot.claim.domain.ClaimType;
import com.jobpilot.claim.domain.ClaimVerificationStatus;
import com.jobpilot.claim.repository.ClaimRepository;
import com.jobpilot.claim.repository.JdbcClaimRepository;
import com.jobpilot.common.exception.BusinessException;
import com.jobpilot.job.domain.JobLifecycleStatus;
import com.jobpilot.job.repository.JdbcJobRepository;
import com.jobpilot.job.repository.JobRepository;
import com.jobpilot.review.domain.ClaimReviewRecord;
import com.jobpilot.review.domain.ClaimReviewStatus;
import com.jobpilot.review.domain.ClaimReviewTask;
import com.jobpilot.testsupport.TestDatabases;
import com.jobpilot.user.repository.UserRepository;

/**
 * {@link ClaimReviewJdbcRepository} 的真实 MySQL 集成测试（E.20-G 编写，E.20-K-R1 改造种子）。
 *
 * <p><b>E.20-K-R1（方案 A）</b>：原种子用内存仓储生成 id，与 V19 的 5 条复合外键不兼容
 * （真库不存在对应父行，5/5 必 FK 违规）。现改为：
 * <ul>
 *   <li>用<b>真实 JDBC 父仓储</b>创建 user / job / application / application_version / claim，
 *       所有 id 均为数据库生成（<b>禁止</b>内存 id 冒充）；</li>
 *   <li><b>每个测试方法独立测试用户</b>（邮箱含 run-id + 方法序号），命名空间
 *       {@code fam-e20k-<runId>-<method>-*} / {@code clm-e20k-<runId>-<method>-*}——
 *       方法间零共享，5 个用例的原有业务断言在无跨方法污染下原样成立（断言强度未降）；</li>
 *   <li>{@code @AfterEach} 按<b>本轮创建清单的精确 ID</b>逆序定向清理
 *       （records → tasks → claims → versions → applications → jobs → user），
 *       每条删除前核对 {@code user_id}，记录受影响行数；不符即报错，不扩大删除范围；</li>
 *   <li>无全表 DELETE / TRUNCATE / DROP；不触碰 E.19-B2 fixture 与其他用户数据。</li>
 * </ul>
 *
 * <p>连接目标由 {@link TestDatabases} 强制：3308 白名单 + 实例指纹（库名/端口/server_uuid）。
 * 未配置 DB_PORT 或不可达时 {@code @BeforeEach} 记 SKIPPED；配置了非法值仍 fail-closed 抛异常。
 */
class JdbcClaimReviewRepositoryTest {

    /** 本次运行的唯一标识：与历史运行、其他测试数据互不冲突。 */
    private static final String RUN_ID = DateTimeFormatter.ofPattern("yyyyMMddHHmmss")
            .withZone(ZoneOffset.UTC).format(Instant.now());

    private static final Clock CLOCK = Clock.systemUTC();
    private static final AtomicInteger METHOD_SEQ = new AtomicInteger();

    private static JdbcTemplate jdbc;
    private static UserRepository users;
    private static JobRepository jobs;
    private static ApplicationRepository applications;
    private static ApplicationVersionRepository versions;
    private static ClaimRepository claims;
    private static ClaimReviewJdbcRepository repository;

    // ---- 本轮（当前测试方法）创建清单：清理只认这些精确 ID ----
    private long testUserId;
    private final List<Long> createdTaskIds = new ArrayList<>();
    private final List<String> createdClaimIds = new ArrayList<>();
    private final List<Long> createdVersionIds = new ArrayList<>();
    private final List<Long> createdApplicationIds = new ArrayList<>();
    private final List<Long> createdJobIds = new ArrayList<>();
    private int methodNo;

    @BeforeAll
    static void setUpClass() {
        // 与既有 Jdbc*RepositoryTest 同款：未配置 DB_PORT 或实例不可达 → 跳过；
        // 配置了非法值（非 3308 / 指纹不符）仍抛异常（fail-closed，不静默通过）。
        if (!TestDatabases.reachable()) {
            return;
        }
        jdbc = new JdbcTemplate(TestDatabases.dataSource());
        users = new com.jobpilot.user.repository.JdbcUserRepository(jdbc);
        jobs = new JdbcJobRepository(jdbc);
        applications = new JdbcApplicationRepository(jdbc);
        versions = new JdbcApplicationVersionRepository(jdbc, CLOCK);
        claims = new JdbcClaimRepository(jdbc);
        repository = new ClaimReviewJdbcRepository(jdbc, CLOCK);
    }

    private boolean probe() {
        return TestDatabases.reachable();
    }

    @BeforeEach
    void setUp() {
        assumeTrue(probe(),
                "NOT_RUN/BLOCKED：本用例需要真实数据库（3308 / jobpilot_test / V19）");
        methodNo = METHOD_SEQ.incrementAndGet();
        // 每个方法独立测试用户：邮箱唯一（run-id + 方法序号），不依赖任何既有用户
        var user = users.insert("e20k-" + RUN_ID + "-" + methodNo + "@example.test",
                "E20K " + RUN_ID + " #" + methodNo,
                // 本测试不做认证，password_hash 仅需满足 NOT NULL；非真实凭据
                "e20k-test-placeholder-not-a-credential");
        testUserId = user.id();
    }

    /**
     * 逆序定向清理（E.20-K-R1 §五）：只按本轮清单的精确 ID 删除，每条核对 user_id，
     * 记录受影响行数；任何预期不符 → 断言失败并列出残留，不扩大删除范围。
     */
    @AfterEach
    void tearDown() {
        if (testUserId == 0) {
            return;
        }
        List<String> problems = new ArrayList<>();
        // 1) 复核子记录（按 task_id + user_id；0 行合法 = 该任务从未提交）
        for (long taskId : createdTaskIds) {
            jdbc.update("DELETE FROM claim_review_records WHERE task_id = ? AND user_id = ?",
                    taskId, testUserId);
        }
        // 2) 复核任务（按 id + user_id）
        for (long taskId : createdTaskIds) {
            int rows = jdbc.update(
                    "DELETE FROM claim_review_tasks WHERE id = ? AND user_id = ?",
                    taskId, testUserId);
            if (rows != 1) {
                problems.add("task id=" + taskId + " 删除行数=" + rows + "（预期 1）");
            }
        }
        // 3) claims（按 user_id + claim_id）
        for (String claimId : createdClaimIds) {
            int rows = jdbc.update(
                    "DELETE FROM claims WHERE user_id = ? AND claim_id = ?", testUserId, claimId);
            if (rows != 1) {
                problems.add("claim " + claimId + " 删除行数=" + rows + "（预期 1）");
            }
        }
        // 4) application_versions（按 id + user_id；父 application 由清单逐一配对）
        for (int index = 0; index < createdVersionIds.size(); index++) {
            long versionId = createdVersionIds.get(index);
            for (long applicationId : createdApplicationIds) {
                int rows = jdbc.update(
                        "DELETE FROM application_versions WHERE id = ? AND user_id = ? "
                                + "AND application_id = ?",
                        versionId, testUserId, applicationId);
                if (rows == 1) {
                    break;
                }
            }
            Integer still = jdbc.queryForObject(
                    "SELECT COUNT(*) FROM application_versions WHERE id = ? AND user_id = ?",
                    Integer.class, versionId, testUserId);
            if (still != null && still != 0) {
                problems.add("version id=" + versionId + " 仍存在（清理失败）");
            }
        }
        // 5) applications
        for (long applicationId : createdApplicationIds) {
            int rows = jdbc.update(
                    "DELETE FROM applications WHERE id = ? AND user_id = ?",
                    applicationId, testUserId);
            if (rows != 1) {
                problems.add("application id=" + applicationId + " 删除行数=" + rows + "（预期 1）");
            }
        }
        // 6) jobs
        for (long jobId : createdJobIds) {
            int rows = jdbc.update(
                    "DELETE FROM jobs WHERE id = ? AND user_id = ?", jobId, testUserId);
            if (rows != 1) {
                problems.add("job id=" + jobId + " 删除行数=" + rows + "（预期 1）");
            }
        }
        // 7) 测试用户（仅本轮创建）
        int userRows = jdbc.update("DELETE FROM users WHERE id = ?", testUserId);
        if (userRows != 1) {
            problems.add("user id=" + testUserId + " 删除行数=" + userRows + "（预期 1）");
        }
        testUserId = 0;
        if (!problems.isEmpty()) {
            throw new AssertionError("定向清理未按预期完成（残留已列出，不扩大删除范围）："
                    + String.join("；", problems));
        }
    }

    // ------------------------------------------------------------------
    // 种子：全部使用真实 JDBC 父仓储（id 由数据库生成并登记）
    // ------------------------------------------------------------------

    /** 一条完整的父记录链 + 任务；返回落库后的任务（含数据库 id）。 */
    private ClaimReviewTask seedTask(String suffix) {
        String familyId = "fam-e20k-" + RUN_ID + "-" + methodNo + "-" + suffix;
        String claimId = "clm-e20k-" + RUN_ID + "-" + methodNo + "-" + suffix;
        String text = "事实 " + claimId;
        claims.insert(new ClaimRepository.NewClaim(testUserId, familyId, claimId, 1,
                ClaimType.SKILL, text, ClaimIds.sha256Hex(text), ClaimSourceType.USER_PROVIDED,
                ClaimVerificationStatus.VERIFIED, null, null));
        createdClaimIds.add(claimId);

        String title = "职位-" + suffix;
        long jobId = jobs.insert(new JobRepository.NewJob(testUserId, "manual", null,
                "dk-e20k-" + RUN_ID + "-" + methodNo + "-" + suffix, title,
                "示例科技", "示例科技", "重庆", null, "JD", ClaimIds.sha256Hex("JD" + title),
                JobLifecycleStatus.ACTIVE, null)).id();
        createdJobIds.add(jobId);

        long applicationId = applications.insert(new ApplicationRepository.NewApplication(
                testUserId, jobId, null, ApplicationStatus.DRAFTED,
                ApplicationEnums.Source.MANUAL, null)).id();
        createdApplicationIds.add(applicationId);

        ApplicationVersion version = versions.appendVersion(testUserId, applicationId,
                ApplicationVersionKind.RESUME, "正文 " + suffix,
                ApplicationVersionCause.CREATE, "tpl-e20k");
        createdVersionIds.add(version.id());

        ClaimReviewTask task = repository.insert(new ClaimReviewTask(0, testUserId, familyId,
                claimId, 1, applicationId, version.id(), version.versionNo(),
                ClaimReviewStatus.PENDING, null, null, null, 0,
                CLOCK.instant(), CLOCK.instant()));
        createdTaskIds.add(task.id());
        return task;
    }

    // ------------------------------------------------------------------
    // 五个用例（业务断言与 E.20-G 版本一致，未降低强度）
    // ------------------------------------------------------------------

    @Test
    @DisplayName("insert：落库成功、自增 id、revision=0、按 id+user 可查")
    void insertAndFindById() {
        ClaimReviewTask task = seedTask("ins");
        assertThat(task.id()).isPositive();

        Optional<ClaimReviewTask> found = repository.findByIdAndUserId(task.id(), testUserId);
        assertThat(found).isPresent();
        assertThat(found.orElseThrow().status()).isEqualTo(ClaimReviewStatus.PENDING);
        assertThat(found.orElseThrow().revision()).isZero();
        // 跨用户（固定不存在 id）不可见
        assertThat(repository.findByIdAndUserId(task.id(), 999_000_001L)).isEmpty();
    }

    @Test
    @DisplayName("insert：同一 (user, family, version) 重复 pending → 40912（uk_review_active）")
    void insertDuplicatePendingRejected() {
        ClaimReviewTask task = seedTask("dup");
        assertThatThrownBy(() -> repository.insert(new ClaimReviewTask(0, task.userId(),
                task.claimFamilyId(), task.claimId(), task.claimVersionNo(),
                task.applicationId(), task.applicationVersionId(), task.materialVersionNo(),
                ClaimReviewStatus.PENDING, null, null, null, 0,
                CLOCK.instant(), CLOCK.instant())))
                .isInstanceOf(BusinessException.class)
                .extracting(ex -> ((BusinessException) ex).errorCode())
                .isEqualTo(com.jobpilot.common.api.ApiErrorCode.CLAIM_REVIEW_ALREADY_OPEN);
    }

    @Test
    @DisplayName("submit：条件更新 + 记录插入同事务；revision 递增；冲突回滚")
    void submitTransactional() {
        ClaimReviewTask task = seedTask("sub");
        Instant now = CLOCK.instant();

        ClaimReviewTask updated = task.withSubmission(
                ClaimReviewStatus.NEEDS_UPDATE, "需要更新", testUserId, now);
        Optional<ClaimReviewRecord> first = repository.submit(updated, 0,
                new ClaimReviewRecord(0, task.id(), testUserId,
                        ClaimReviewStatus.NEEDS_UPDATE, 1, "需要更新", testUserId, now));
        assertThat(first).isPresent();
        assertThat(first.orElseThrow().revision()).isEqualTo(1);
        assertThat(repository.findByIdAndUserId(task.id(), testUserId)
                .orElseThrow().revision()).isEqualTo(1);

        // 用过期 revision 提交 → empty，无新记录（任务未推进、记录不存在）
        // 契约：record.revision 必须 = expectedRevision+1（E.20-F-R2 §二），
        // 这里 expected=0 → record.revision=1（与仓储前置校验一致）。
        ClaimReviewTask stale = repository.findByIdAndUserId(task.id(), testUserId).orElseThrow()
                .withSubmission(ClaimReviewStatus.REVIEWED, "过期", testUserId, now);
        assertThat(repository.submit(stale, 0,
                new ClaimReviewRecord(0, task.id(), testUserId,
                        ClaimReviewStatus.REVIEWED, 1, "过期", testUserId, now))).isEmpty();
        assertThat(repository.findRecords(testUserId, task.id())).hasSize(1);
        assertThat(repository.findByIdAndUserId(task.id(), testUserId)
                .orElseThrow().revision()).isEqualTo(1);

        // 正常第二次提交 → revision=2，历史两条按序
        ClaimReviewTask again = repository.findByIdAndUserId(task.id(), testUserId).orElseThrow()
                .withSubmission(ClaimReviewStatus.REVIEWED, "看过了", testUserId, now);
        assertThat(repository.submit(again, 1,
                new ClaimReviewRecord(0, task.id(), testUserId,
                        ClaimReviewStatus.REVIEWED, 2, "看过了", testUserId, now))).isPresent();
        List<ClaimReviewRecord> records = repository.findRecords(testUserId, task.id());
        assertThat(records).extracting(ClaimReviewRecord::revision)
                .containsExactly(1, 2);
        // 租户隔离：他人查不到记录
        assertThat(repository.findRecords(999_000_001L, task.id())).isEmpty();
    }

    @Test
    @DisplayName("并发 submit：同一旧 revision 多线程 → 恰一胜，记录 revision 唯一")
    void concurrentSubmitOnlyOneWins() throws Exception {
        ClaimReviewTask task = seedTask("conc");
        int threads = 6;
        ExecutorService pool = Executors.newFixedThreadPool(threads);
        CountDownLatch gate = new CountDownLatch(1);
        List<Future<Boolean>> futures = new ArrayList<>();
        try {
            for (int index = 0; index < threads; index++) {
                Callable<Boolean> job = () -> {
                    gate.await(10, TimeUnit.SECONDS);
                    Instant now = CLOCK.instant();
                    ClaimReviewTask updated = task.withSubmission(
                            ClaimReviewStatus.REVIEWED, "并发", testUserId, now);
                    return repository.submit(updated, 0,
                            new ClaimReviewRecord(0, task.id(), testUserId,
                                    ClaimReviewStatus.REVIEWED, 1, "并发", testUserId, now))
                            .isPresent();
                };
                futures.add(pool.submit(job));
            }
            gate.countDown();
            int succeeded = 0;
            for (Future<Boolean> future : futures) {
                if (future.get(20, TimeUnit.SECONDS)) {
                    succeeded++;
                }
            }
            assertThat(succeeded).isEqualTo(1);
            List<ClaimReviewRecord> records = repository.findRecords(testUserId, task.id());
            assertThat(records).hasSize(1);
            assertThat(records.get(0).revision()).isEqualTo(1);
            assertThat(repository.findByIdAndUserId(task.id(), testUserId)
                    .orElseThrow().revision()).isEqualTo(1);
        } finally {
            pool.shutdownNow();
        }
    }

    @Test
    @DisplayName("列表与族计数：分页、状态过滤、跨用户不可见")
    void listAndCounts() {
        ClaimReviewTask pending = seedTask("lst1");
        ClaimReviewTask other = seedTask("lst2");
        Instant now = CLOCK.instant();
        ClaimReviewTask reviewed = repository
                .findByIdAndUserId(other.id(), testUserId).orElseThrow()
                .withSubmission(ClaimReviewStatus.REVIEWED, "看过", testUserId, now);
        repository.submit(reviewed, 0,
                new ClaimReviewRecord(0, other.id(), testUserId,
                        ClaimReviewStatus.REVIEWED, 1, "看过", testUserId, now));

        assertThat(repository.findByUserId(testUserId, null, 1, 10))
                .extracting(ClaimReviewTask::id)
                .contains(pending.id(), other.id());
        assertThat(repository.findByUserId(testUserId, ClaimReviewStatus.PENDING, 1, 10))
                .extracting(ClaimReviewTask::id)
                .containsExactly(pending.id());
        assertThat(repository.countByUserId(testUserId, ClaimReviewStatus.REVIEWED))
                .isEqualTo(1);
        assertThat(repository.countByUserId(999_000_001L, null)).isZero();
        assertThat(repository.countByUserIdAndClaimFamily(testUserId, pending.claimFamilyId(),
                ClaimReviewStatus.PENDING)).isEqualTo(1);
        // findOpen 只看 pending
        assertThat(repository.findOpen(testUserId, other.applicationVersionId(),
                other.claimFamilyId())).isEmpty();
        assertThat(repository.findOpen(testUserId, pending.applicationVersionId(),
                pending.claimFamilyId())).isPresent();
    }
}
