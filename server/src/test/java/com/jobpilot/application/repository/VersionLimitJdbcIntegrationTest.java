package com.jobpilot.application.repository;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.time.Clock;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import com.jobpilot.application.domain.ApplicationVersion;
import com.jobpilot.application.domain.ApplicationVersionCause;
import com.jobpilot.application.domain.ApplicationVersionKind;
import com.jobpilot.common.api.ApiErrorCode;
import com.jobpilot.common.exception.BusinessException;
import com.jobpilot.testsupport.TestDatabases;

/**
 * 版本上限与父行锁的<b>真实 MySQL</b>验证（E.10-C / N-7、N-9）。
 *
 * <h2>为什么必须连真库</h2>
 * <p>本类要证明的是"并发创建不可能越过 50 上限"——这依赖
 * {@code SELECT id FROM applications ... FOR UPDATE} 在<b>真实 InnoDB</b> 上的阻塞语义。
 * 内存测试只能证明调用顺序（见 {@code ApplicationVersionLockProtocolTest}），
 * 不能替代本类。
 *
 * <h2>协议（与生产一致）</h2>
 * <pre>
 *   BEGIN
 *     SELECT id FROM applications WHERE user_id=? AND id=? FOR UPDATE   -- 父行锁
 *     SELECT version_no FROM application_versions ... FOR UPDATE        -- 当前读整组
 *     INSERT INTO application_versions ...                              -- 分配号并写入
 *   COMMIT
 * </pre>
 *
 * <p><b>数据隔离</b>：全部夹具挂在 {@code user_id = 950} 下，固定使用
 * {@link TestDatabases#SCHEMA}（{@code jobpilot_test}），每个用例前清理该用户数据。
 *
 * <p><b>Docker 未运行时</b>：{@code @BeforeEach} 的 {@code assumeTrue} 使全部用例跳过，
 * 如实标记为 BLOCKED，不得计入 PASS。
 */
class VersionLimitJdbcIntegrationTest {

    private static final long USER = 950L;

    private static final long JOB = 950L;

    private static final long APP = 950L;

    private static final String BLOCKED =
            "BLOCKED：MySQL 不可达——父行锁/并发上限需要真实数据库";

    private static boolean dbAvailable = false;

    private static JdbcTemplate jdbc;

    private static TransactionTemplate txTemplate;

    private static JdbcApplicationRepository applications;

    private static JdbcApplicationVersionRepository versions;

    @BeforeAll
    static void bootInfrastructure() {
        dbAvailable = TestDatabases.reachable();
        if (!dbAvailable) {
            return;
        }
        javax.sql.DataSource dataSource = TestDatabases.dataSource();
        jdbc = new JdbcTemplate(dataSource);
        txTemplate = new TransactionTemplate(new DataSourceTransactionManager(dataSource));
        applications = new JdbcApplicationRepository(jdbc);
        versions = new JdbcApplicationVersionRepository(jdbc, Clock.systemUTC());
    }

    @AfterAll
    static void clearInfrastructure() {
        jdbc = null;
        txTemplate = null;
        applications = null;
        versions = null;
    }

    @BeforeEach
    void setUp() {
        assumeTrue(dbAvailable, BLOCKED);
        cleanup();
        seed();
    }

    // ------------------------------------------------------------------
    // 夹具
    // ------------------------------------------------------------------

    private void cleanup() {
        jdbc.update("DELETE FROM approvals WHERE user_id = ?", USER);
        jdbc.update("DELETE FROM generation_claim_refs WHERE user_id = ?", USER);
        jdbc.update("DELETE FROM application_versions WHERE user_id = ?", USER);
        jdbc.update("DELETE FROM applications WHERE user_id = ?", USER);
        jdbc.update("DELETE FROM jobs WHERE user_id = ?", USER);
        jdbc.update("DELETE FROM users WHERE id = ?", USER);
    }

    private void seed() {
        jdbc.update("INSERT INTO users (id, email, password_hash, display_name, status, created_at) "
                        + "VALUES (?, ?, ?, ?, 'active', NOW())",
                USER, "fixture-version-limit-950@example.test",
                "$argon2id$v=19$m=19456,t=2,p=1$itlimit$hash", "fixture-version-limit");
        jdbc.update("INSERT INTO jobs (id, user_id, source_platform, dedupe_key, title, company, "
                        + "lifecycle_status, first_seen, last_seen, created_at) "
                        + "VALUES (?, ?, 'manual', ?, 'Fixture Job', 'Fixture Co', 'active', "
                        + "NOW(), NOW(), NOW())",
                JOB, USER, "fixture-version-limit-job-950");
        jdbc.update("INSERT INTO applications (id, user_id, job_id, status, source, created_at) "
                        + "VALUES (?, ?, ?, 'drafted', 'manual', NOW())", APP, USER, JOB);
    }

    /** 生产同款协议：父行锁 + 版本写入，同一事务。 */
    private ApplicationVersion appendUnderParentLock(ApplicationVersionKind kind, String content) {
        return txTemplate.execute(status -> {
            applications.lockByIdAndUserId(USER, APP);
            return versions.appendVersion(USER, APP, kind, content,
                    ApplicationVersionCause.USER_EDIT, "jdbc-test");
        });
    }

    private int countVersions(ApplicationVersionKind kind) {
        Integer count = jdbc.queryForObject(
                "SELECT COUNT(*) FROM application_versions "
                        + "WHERE user_id = ? AND application_id = ? AND kind = ?",
                Integer.class, USER, APP, kind.dbValue());
        return count == null ? 0 : count;
    }

    // ------------------------------------------------------------------
    // N-9：50 / 51 边界
    // ------------------------------------------------------------------

    @Test
    @DisplayName("N-9 JDBC：第 1–50 个版本成功；第 51 个 42211，且 50 个历史完整、哈希不变")
    void fiftyVersionsSucceedAndFiftyFirstRejected() {
        for (int versionNo = 1;
                versionNo <= ApplicationVersionRepository.MAX_VERSIONS_PER_KIND; versionNo++) {
            ApplicationVersion created = appendUnderParentLock(
                    ApplicationVersionKind.RESUME, "第" + versionNo + "版正文");
            assertThat(created.versionNo()).isEqualTo(versionNo);
        }
        assertThat(countVersions(ApplicationVersionKind.RESUME))
                .isEqualTo(ApplicationVersionRepository.MAX_VERSIONS_PER_KIND);

        assertThatThrownBy(() -> appendUnderParentLock(
                ApplicationVersionKind.RESUME, "第 51 版正文"))
                .isInstanceOf(BusinessException.class)
                .satisfies(ex -> assertThat(((BusinessException) ex).errorCode())
                        .isEqualTo(ApiErrorCode.APPLICATION_VERSION_LIMIT_REACHED));

        // 失败不留任何行
        assertThat(countVersions(ApplicationVersionKind.RESUME))
                .isEqualTo(ApplicationVersionRepository.MAX_VERSIONS_PER_KIND);
        assertThat(jdbc.queryForObject(
                "SELECT COUNT(*) FROM application_versions "
                        + "WHERE user_id = ? AND application_id = ? AND version_no > ?",
                Integer.class, USER, APP,
                ApplicationVersionRepository.MAX_VERSIONS_PER_KIND)).isZero();

        // 首尾正文与哈希未被改写
        ApplicationVersion first = versions.findVersion(USER, APP, firstVersionId());
        assertThat(first.content()).isEqualTo("第1版正文");
        assertThat(first.contentHash())
                .isEqualTo(com.jobpilot.application.domain.ContentHash.sha256Hex("第1版正文"));
        ApplicationVersion last = versions.findCurrent(
                USER, APP, ApplicationVersionKind.RESUME).orElseThrow();
        assertThat(last.versionNo())
                .isEqualTo(ApplicationVersionRepository.MAX_VERSIONS_PER_KIND);
        assertThat(last.content())
                .isEqualTo("第" + ApplicationVersionRepository.MAX_VERSIONS_PER_KIND + "版正文");
    }

    private long firstVersionId() {
        Long id = jdbc.queryForObject(
                "SELECT id FROM application_versions "
                        + "WHERE user_id = ? AND application_id = ? AND kind = 'resume' "
                        + "AND version_no = 1",
                Long.class, USER, APP);
        return id == null ? 0L : id;
    }

    @Test
    @DisplayName("N-9 JDBC 上限按 kind 独立：resume 满 50 后 cover 仍可从 v1 开始")
    void limitIsPerKindInJdbc() {
        for (int versionNo = 1;
                versionNo <= ApplicationVersionRepository.MAX_VERSIONS_PER_KIND; versionNo++) {
            appendUnderParentLock(ApplicationVersionKind.RESUME, "第" + versionNo + "版");
        }
        assertThatThrownBy(() -> appendUnderParentLock(ApplicationVersionKind.RESUME, "溢出"))
                .isInstanceOf(BusinessException.class);

        ApplicationVersion cover = appendUnderParentLock(ApplicationVersionKind.COVER, "求职信");
        assertThat(cover.versionNo()).isEqualTo(1);
        assertThat(countVersions(ApplicationVersionKind.COVER)).isEqualTo(1);
    }

    @Test
    @DisplayName("N-9 JDBC 并发：60 并发在父行锁下只能写下 50 个，版本号 1..50 唯一，永不越过上限")
    void concurrentAppendNeverExceedsLimit() throws Exception {
        int threads = 60;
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
                        appendUnderParentLock(ApplicationVersionKind.RESUME, "并发第" + seq + "版");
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
                future.get(60, TimeUnit.SECONDS);
            }
        } finally {
            pool.shutdownNow();
        }

        assertThat(unexpected.get()).as("不得出现 42211 之外的失败（如死锁/唯一键冲突）").isZero();
        assertThat(success.get())
                .isEqualTo(ApplicationVersionRepository.MAX_VERSIONS_PER_KIND);
        assertThat(limited.get()).isEqualTo(threads
                - ApplicationVersionRepository.MAX_VERSIONS_PER_KIND);
        assertThat(countVersions(ApplicationVersionKind.RESUME))
                .isEqualTo(ApplicationVersionRepository.MAX_VERSIONS_PER_KIND);
        assertThat(jdbc.queryForObject(
                "SELECT COUNT(DISTINCT version_no) FROM application_versions "
                        + "WHERE user_id = ? AND application_id = ? AND kind = 'resume'",
                Integer.class, USER, APP))
                .isEqualTo(ApplicationVersionRepository.MAX_VERSIONS_PER_KIND);
    }
}
