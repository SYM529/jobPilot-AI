package com.jobpilot.approval.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import javax.sql.DataSource;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.EnableTransactionManagement;
import org.springframework.transaction.support.TransactionTemplate;

import com.jobpilot.application.repository.JdbcApplicationRepository;
import com.jobpilot.application.repository.JdbcApplicationVersionRepository;
import com.jobpilot.approval.domain.Approval;
import com.jobpilot.approval.repository.ApprovalAuditRepository;
import com.jobpilot.approval.repository.JdbcApprovalAuditRepository;
import com.jobpilot.approval.repository.JdbcApprovalRepository;
import com.jobpilot.common.api.ApiErrorCode;
import com.jobpilot.common.exception.BusinessException;
import com.jobpilot.testsupport.TestDatabases;

/**
 * 审批链路的<b>真实 MySQL 并发与事务测试</b>（E.7-F-D 建立，E.7-F-E 扩展）。
 *
 * <p><b>为什么必须连真库</b>：{@code ApprovalService} 有进程内 {@code synchronized}
 * 保护，但那只对"单 JVM 单实例"成立。本类**故意创建两个 {@code ApprovalService} 实例**
 * （各自独立），使进程内锁失效，从而让并发正确性完全依赖数据库层：
 * <ul>
 *   <li>{@code SELECT ... FROM applications ... FOR UPDATE} 行锁（串行化临界区）；</li>
 *   <li><b>锁后的当前读</b>（{@code approvals ... FOR UPDATE}）——E.7-F-E 方案 A 的核心；</li>
 *   <li>{@code uk_approvals_app_type_no} 唯一键（同申请同类型同版本只能一条）；</li>
 *   <li>{@code CAS_CONSUME_SQL} 条件更新（单次消费）。</li>
 * </ul>
 *
 * <p><b>事务真实性</b>：用最小 Spring 容器注册 {@code DataSourceTransactionManager}
 * + {@code @EnableTransactionManagement}，使 {@code @Transactional}（含
 * {@code REQUIRES_NEW}）真正生效；这样"审计失败→回滚""拒绝审计扛住外层回滚"
 * 测的才是真事务，而不是内存替身。
 *
 * <p><b>不触碰应用配置</b>：不改 {@code app.persistence.mode}、不改任何 yml，
 * 只在自己的测试容器里组装 JDBC 适配器。
 *
 * <p><b>数据隔离</b>：全部夹具挂在 {@code user_id = 901} 下，每个用例前清理该用户的
 * approvals / versions / applications / jobs / action_logs。
 */
class ApprovalJdbcConcurrencyIntegrationTest {

    private static final long USER = 901L;

    private static final long JOB = 901L;

    private static final long APP = 901L;

    private static final long V1 = 901L;

    private static final long V2 = 902L;

    private static final String HASH_V1 = "a".repeat(64);

    private static final String HASH_V2 = "b".repeat(64);

    /** 可推进的时钟：用于"过期审批"场景（不 sleep 真实时间）。 */
    static final class MutableClock extends Clock {
        private volatile Instant now = Instant.parse("2026-11-29T00:00:00Z");

        void reset() {
            now = Instant.parse("2026-11-29T00:00:00Z");
        }

        void advance(Duration d) {
            now = now.plus(d);
        }

        @Override
        public ZoneId getZone() {
            return ZoneId.of("UTC");
        }

        @Override
        public Clock withZone(ZoneId zone) {
            return this;
        }

        @Override
        public Instant instant() {
            return now;
        }
    }

    private static final MutableClock CLOCK = new MutableClock();

    /** 可开关的审计实现：命中指定 action 时抛错，用来验证事务边界。 */
    static final class FailingAudit implements ApprovalAuditRepository {
        /** null = 不注入故障；否则命中该 action 时抛错。 */
        static volatile String failOnAction = null;

        private final ApprovalAuditRepository delegate;

        FailingAudit(ApprovalAuditRepository delegate) {
            this.delegate = delegate;
        }

        @Override
        public Entry append(long userId, String action, long approvalId, String contentHash,
                String reason) {
            if (action.equals(failOnAction)) {
                throw new IllegalStateException("simulated audit write failure: " + action);
            }
            return delegate.append(userId, action, approvalId, contentHash, reason);
        }

        @Override
        public List<Entry> forUser(long userId) {
            return delegate.forUser(userId);
        }

        @Override
        public List<Entry> forApproval(long userId, long approvalId) {
            return delegate.forApproval(userId, approvalId);
        }
    }

    @Configuration
    @EnableTransactionManagement
    static class TxConfig {

        @Bean
        DataSource dataSource() {
            return newDataSource();
        }

        @Bean
        PlatformTransactionManager transactionManager(DataSource ds) {
            return new DataSourceTransactionManager(ds);
        }

        @Bean
        JdbcTemplate jdbc(DataSource ds) {
            return new JdbcTemplate(ds);
        }

        @Bean
        TransactionTemplate txTemplate(PlatformTransactionManager tm) {
            return new TransactionTemplate(tm);
        }

        @Bean("jdbcAudit")
        ApprovalAuditRepository jdbcAudit(JdbcTemplate jdbc) {
            return new JdbcApprovalAuditRepository(jdbc, CLOCK);
        }

        @Bean("failingAudit")
        ApprovalAuditRepository failingAudit(JdbcTemplate jdbc) {
            return new FailingAudit(new JdbcApprovalAuditRepository(jdbc, CLOCK));
        }

        /** 正常拒绝审计写入器：Spring 代理 → REQUIRES_NEW 生效。 */
        @Bean
        ApprovalRejectAuditRecorder rejectRecorder(
                @Qualifier("jdbcAudit") ApprovalAuditRepository audit) {
            return new ApprovalRejectAuditRecorder(audit);
        }

        /** 故障注入的拒绝审计写入器：同样经 Spring 代理。 */
        @Bean
        ApprovalRejectAuditRecorder failingRejectRecorder(
                @Qualifier("failingAudit") ApprovalAuditRepository audit) {
            return new ApprovalRejectAuditRecorder(audit);
        }

        /** 实例 A：独立的仓储与独立的实例级锁。 */
        @Bean
        ApprovalService serviceA(JdbcTemplate jdbc,
                @Qualifier("jdbcAudit") ApprovalAuditRepository audit,
                ApprovalRejectAuditRecorder rejectRecorder) {
            return build(jdbc, audit, rejectRecorder);
        }

        /** 实例 B：与 A 无共享状态，用来证明"库层而非 JVM 锁"在兜底。 */
        @Bean
        ApprovalService serviceB(JdbcTemplate jdbc,
                @Qualifier("jdbcAudit") ApprovalAuditRepository audit,
                ApprovalRejectAuditRecorder rejectRecorder) {
            return build(jdbc, audit, rejectRecorder);
        }

        /** 审计可注入失败的实例（普通审计与拒绝审计都走故障实现）。 */
        @Bean
        ApprovalService serviceFailingAudit(JdbcTemplate jdbc,
                @Qualifier("failingAudit") ApprovalAuditRepository failingAudit,
                ApprovalRejectAuditRecorder failingRejectRecorder) {
            return build(jdbc, failingAudit, failingRejectRecorder);
        }

        private static ApprovalService build(JdbcTemplate jdbc, ApprovalAuditRepository audit,
                ApprovalRejectAuditRecorder rejectRecorder) {
            return new ApprovalService(
                    new JdbcApprovalRepository(jdbc, CLOCK),
                    audit,
                    new JdbcApplicationRepository(jdbc),
                    new JdbcApplicationVersionRepository(jdbc, CLOCK),
                    CLOCK,
                    rejectRecorder);
        }
    }

    private static volatile boolean dbAvailable = false;

    private static AnnotationConfigApplicationContext context;

    private static JdbcTemplate jdbc;

    private static TransactionTemplate txTemplate;

    private static ApprovalService serviceA;

    private static ApprovalService serviceB;

    private static ApprovalService serviceFailingAudit;

    /**
     * "线程池未确认终止"的不安全标记（S-1-R）。
     *
     * <p><b>为什么是静态的</b>：本类未声明 {@code @TestInstance}，JUnit 5 默认
     * {@code PER_METHOD}——每个测试方法拿到的是<b>新实例</b>，实例字段随方法结束即丢弃。
     * 若把标记放在实例字段上，下一个用例的 {@code @BeforeEach} 根本看不到它，
     * 保护形同虚设。
     *
     * <p><b>为什么置位后不清除</b>：一旦某个 worker 的终止无法确认，库里可能随时出现
     * 迟到的 {@code action_logs} 写入；此时任何 {@code DELETE FROM users} 都可能与之并发。
     * 只有人工确认（重启测试 JVM 或手工清理）才应解除，代码里不做自动恢复。
     */
    private static final AtomicReference<String> UNSAFE_CLEANUP = new AtomicReference<>();

    /**
     * {@link #closePool(ExecutorService)} 的总等待预算：阶段一（正常关闭等待）与
     * 阶段二（强制关闭后的等待）<b>共用同一截止期限</b>，因此重复中断不会把总时长拉长。
     */
    private static final long TERMINATION_BUDGET_NANOS =
            TimeUnit.SECONDS.toNanos(Long.getLong("jobpilot.test.pool.terminationBudgetSeconds", 20L));

    /** 当前是否处于"线程池未确认终止"状态；{@code null} 表示安全。 */
    static String unsafeCleanupReason() {
        return UNSAFE_CLEANUP.get();
    }

    @BeforeAll
    static void bootContext() {
        try (Connection ignored = openConnection()) {
            dbAvailable = true;
        } catch (Exception ex) {
            dbAvailable = false;
            return;
        }
        context = new AnnotationConfigApplicationContext(TxConfig.class);
        jdbc = context.getBean(JdbcTemplate.class);
        txTemplate = context.getBean(TransactionTemplate.class);
        serviceA = context.getBean("serviceA", ApprovalService.class);
        serviceB = context.getBean("serviceB", ApprovalService.class);
        serviceFailingAudit = context.getBean("serviceFailingAudit", ApprovalService.class);
    }

    @AfterAll
    static void closeContext() {
        if (context != null) {
            context.close();
        }
    }

    @BeforeEach
    void setUp() {
        // S-1-R：不安全状态优先于"数据库不可达"判断——上一用例若遗留未终止线程，
        // 本用例的 cleanup 会与那条迟到事务并发，必须整条跳过并显式记为 BLOCKED。
        String unsafe = unsafeCleanupReason();
        assumeTrue(unsafe == null,
                "BLOCKED：上一用例的线程池未确认终止，本用例禁止执行任何数据库 cleanup —— " + unsafe);
        assumeTrue(dbAvailable, "BLOCKED：MySQL 不可达——真实并发/事务测试需要真实数据库");
        CLOCK.reset();
        FailingAudit.failOnAction = null;
        cleanup();
        seed();
    }

    // ------------------------------------------------------------------
    // 夹具
    // ------------------------------------------------------------------

    private void cleanup() {
        // S-1-R 第二道闸：即使有人从别处调用 cleanup()，也不允许在不安全状态下删数据。
        String unsafe = unsafeCleanupReason();
        if (unsafe != null) {
            throw new IllegalStateException("BLOCKED：线程池未确认终止，拒绝执行数据库 cleanup —— " + unsafe);
        }
        jdbc.update("DELETE FROM action_logs WHERE user_id = ?", USER);
        jdbc.update("DELETE FROM approvals WHERE user_id = ?", USER);
        jdbc.update("DELETE FROM application_versions WHERE user_id = ?", USER);
        jdbc.update("DELETE FROM applications WHERE user_id = ?", USER);
        jdbc.update("DELETE FROM jobs WHERE user_id = ?", USER);
        jdbc.update("DELETE FROM users WHERE id = ?", USER);
    }

    private void seed() {
        jdbc.update("INSERT INTO users (id, email, password_hash, display_name, status, created_at) "
                        + "VALUES (?, ?, ?, ?, 'active', NOW())",
                USER, "fixture-approval-901@example.test",
                "$argon2id$v=19$m=19456,t=2,p=1$itappr$hash", "fixture-approval");
        jdbc.update("INSERT INTO jobs (id, user_id, source_platform, dedupe_key, title, company, "
                        + "lifecycle_status, first_seen, last_seen, created_at) "
                        + "VALUES (?, ?, 'manual', ?, 'Fixture Job', 'Fixture Co', 'active', NOW(), NOW(), NOW())",
                JOB, USER, "fixture-approval-job-901");
        jdbc.update("INSERT INTO applications (id, user_id, job_id, status, source, created_at) "
                        + "VALUES (?, ?, ?, 'drafted', 'manual', NOW())",
                APP, USER, JOB);
        jdbc.update("INSERT INTO application_versions (id, user_id, application_id, version_no, kind, "
                        + "content_json, content_hash, cause, created_at) VALUES "
                        + "(?, ?, ?, 1, 'cover', '{\"text\":\"v1\"}', ?, 'create', NOW()), "
                        + "(?, ?, ?, 2, 'cover', '{\"text\":\"v2\"}', ?, 'create', NOW())",
                V1, USER, APP, HASH_V1,
                V2, USER, APP, HASH_V2);
    }

    // ------------------------------------------------------------------
    // 并发批准（方案 A 的核心验证）
    // ------------------------------------------------------------------

    @Test
    @DisplayName("两连接并发批准同一版本：锁后当前读命中幂等，恰好 1 行、无唯一键异常")
    void concurrentApprove_sameVersion_singleRow() throws Exception {
        // E.19-B2-R1：本轮批准<b>当前版本</b> V2（库里 version_no 最大者为当前版本）。
        // 原写法批 V1，而种子已建 V2，按 N-1 裁决 V1 一开始就是"非当前版本"，
        // 必然先撞 42210 而测不到"同一版本并发批准"的幂等路径。
        ApprovalService.ApproveCommand cmd = new ApprovalService.ApproveCommand(V2, null);

        CountDownLatch gate = new CountDownLatch(1);
        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            Future<Approval> a = pool.submit(() -> {
                gate.await();
                return serviceA.approve(USER, APP, cmd);
            });
            Future<Approval> b = pool.submit(() -> {
                gate.await();
                return serviceB.approve(USER, APP, cmd);
            });
            gate.countDown();

            // 两个实例各自拿锁 → 只有库层行锁 + 锁后当前读能兜底。
            // 若锁后仍用普通一致性读，这里会抛 DuplicateKeyException（E.7-F-D 的失败态）。
            //
            // S-1：两个 Future 都必须被等待。旧写法 `a.get(); b.get();` 在 a 抛错时
            // 会直接跳到 finally，导致 b 的工作线程仍可能在跑、事务仍在途，
            // 污染下一个用例的 @BeforeEach cleanup（fk_action_logs_user）。
            List<Approval> both = awaitResults(List.of(a, b));
            Approval ra = both.get(0);
            Approval rb = both.get(1);

            assertThat(ra.id()).isEqualTo(rb.id());
            assertThat(countApproved()).isEqualTo(1);
            assertThat(countAll()).isEqualTo(1);
        } finally {
            closePool(pool);
        }
    }

    @Test
    @DisplayName("两连接并发批准当前版本与非当前版本：只有当前版本成功，另一个 42210（E.10-C / N-1）")
    void concurrentApprove_differentVersions_atMostOneApproved() throws Exception {
        AtomicInteger success = new AtomicInteger();
        AtomicInteger superseded = new AtomicInteger();
        CountDownLatch gate = new CountDownLatch(1);
        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            Future<?> a = pool.submit(() -> {
                try {
                    gate.await();
                    serviceA.approve(USER, APP, new ApprovalService.ApproveCommand(V1, null));
                    success.incrementAndGet();
                } catch (BusinessException ex) {
                    if (ex.errorCode() == ApiErrorCode.APPROVAL_SUPERSEDED) {
                        superseded.incrementAndGet();
                    } else {
                        throw ex;
                    }
                } catch (InterruptedException ex) {
                    Thread.currentThread().interrupt();
                    throw new IllegalStateException(ex);
                }
            });
            Future<?> b = pool.submit(() -> {
                try {
                    gate.await();
                    serviceB.approve(USER, APP, new ApprovalService.ApproveCommand(V2, null));
                    success.incrementAndGet();
                } catch (BusinessException ex) {
                    if (ex.errorCode() == ApiErrorCode.APPROVAL_SUPERSEDED) {
                        superseded.incrementAndGet();
                    } else {
                        throw ex;
                    }
                } catch (InterruptedException ex) {
                    Thread.currentThread().interrupt();
                    throw new IllegalStateException(ex);
                }
            });
            gate.countDown();
            // S-1：任一 Future 抛错不得跳过另一个的等待（见 awaitAll 注释）。
            awaitAll(List.of(a, b));

            // N-1 裁决后：V1 是非当前版本（库里已有 version_no=2），必须被 42210 拒绝；
            // 只有当前版本 V2 产生审批，且不存在"旧的 APPROVED 被新的批准作废"这种中间态。
            assertThat(success.get()).isEqualTo(1);
            assertThat(superseded.get()).isEqualTo(1);
            assertThat(countApproved()).isEqualTo(1);
            assertThat(countAll()).as("非当前版本不得留下任何审批行").isEqualTo(1);
            assertThat(jdbc.queryForObject(
                    "SELECT COUNT(*) FROM approvals WHERE user_id = ? AND status = 'voided'",
                    Integer.class, USER)).isZero();
            assertThat(jdbc.queryForObject(
                    "SELECT COUNT(*) FROM approvals WHERE user_id = ? AND version_no = 1",
                    Integer.class, USER)).isZero();
        } finally {
            closePool(pool);
        }
    }

    @Test
    @DisplayName("确定性反向时序：等锁的事务拿到锁后必须读到已提交的最新状态（不依赖线程启动先后）")
    void waitingApprove_readsCommittedStateAfterLock() throws Exception {
        ExecutorService pool = Executors.newSingleThreadExecutor();
        Connection holder = null;
        try {
            // ① 用一条独立连接模拟"先到的那个事务"：先占住 applications 父记录行锁
            holder = openConnection();
            holder.setAutoCommit(false);
            try (PreparedStatement ps = holder.prepareStatement(
                    "SELECT id FROM applications WHERE user_id = ? AND id = ? FOR UPDATE")) {
                ps.setLong(1, USER);
                ps.setLong(2, APP);
                try (ResultSet rs = ps.executeQuery()) {
                    assertThat(rs.next()).isTrue();
                }
            }

            // ② 后到的事务（serviceA）此刻必然阻塞在锁上 —— 顺序由锁决定，不靠线程启动顺序
            CountDownLatch started = new CountDownLatch(1);
            Future<Approval> waiting = pool.submit(() -> {
                started.countDown();
                return serviceA.approve(USER, APP, new ApprovalService.ApproveCommand(V2, null));
            });
            assertThat(started.await(5, TimeUnit.SECONDS)).isTrue();
            Thread.sleep(500);
            assertThat(waiting.isDone()).as("锁被占用时后到事务必须等待").isFalse();

            // ③ 占用者在本事务内插入"先到的批准"并提交（真实提交，不是伪造内存状态）
            //    必须针对当前版本 V2（N-1 之后 V1 已是非当前版本）
            long winnerId;
            try (PreparedStatement ps = holder.prepareStatement(
                    "INSERT INTO approvals (user_id, application_id, application_version_id, "
                            + "content_type, content_hash, version_no, status, approved_at, "
                            + "approved_by, created_at) "
                            + "VALUES (?, ?, ?, 'cover', ?, 2, 'approved', NOW(), ?, NOW())",
                    PreparedStatement.RETURN_GENERATED_KEYS)) {
                ps.setLong(1, USER);
                ps.setLong(2, APP);
                ps.setLong(3, V2);
                ps.setString(4, HASH_V2);
                ps.setLong(5, USER);
                ps.executeUpdate();
                try (ResultSet keys = ps.getGeneratedKeys()) {
                    assertThat(keys.next()).isTrue();
                    winnerId = keys.getLong(1);
                }
            }
            holder.commit();

            // ④ 后到事务解除阻塞后，若"锁后读"仍是旧快照，就会重复插入 → DuplicateKeyException；
            //    正确行为是读到刚提交的同版本批准，走幂等分支返回同一条
            Approval result = waiting.get(20, TimeUnit.SECONDS);
            assertThat(result.id()).isEqualTo(winnerId);
            assertThat(countApproved()).isEqualTo(1);
            assertThat(countAll()).isEqualTo(1);
        } finally {
            if (holder != null) {
                try {
                    holder.rollback();
                } catch (Exception ignored) {
                    // 已提交或已关闭
                }
                holder.close();
            }
            closePool(pool);
        }
    }

    @Test
    @DisplayName("真实并发消费：CAS 条件更新保证只有一次成功，另一个 40910")
    void concurrentConsume_onlyOneWins() throws Exception {
        // 必须批准"当前版本"（V2）：consume 会先判"是否已被更新版本取代"（42210），
        // 若批准 V1 而库里已有 V2，则会先撞 42210 而测不到 CAS。
        Approval approval = serviceA.approve(USER, APP, new ApprovalService.ApproveCommand(V2, null));
        ApprovalService.ConsumeCommand cmd =
                new ApprovalService.ConsumeCommand(V2, HASH_V2);

        AtomicInteger success = new AtomicInteger();
        AtomicInteger conflict = new AtomicInteger();
        CountDownLatch gate = new CountDownLatch(1);
        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            List<Future<?>> futures = List.of(
                    pool.submit(() -> consume(gate, serviceA, approval.id(), cmd, success, conflict)),
                    pool.submit(() -> consume(gate, serviceB, approval.id(), cmd, success, conflict)));
            gate.countDown();
            // S-1：逐个等待（某个失败也继续等其余），避免遗留线程污染下一个用例。
            awaitAll(futures);
        } finally {
            closePool(pool);
        }

        assertThat(success.get()).as("只有一次消费成功").isEqualTo(1);
        assertThat(conflict.get()).as("另一个以 40910 失败").isEqualTo(1);

        Approval after = serviceA.detail(USER, approval.id());
        assertThat(after.consumedAt()).isNotNull();
        // 落败方的拒绝审计必须留痕（E.7-F-E 修复 F-3 后的可观测结果）
        //
        // E.19-B2-R2：失败方的拒绝理由取决于<b>合法但不确定</b>的交错——
        //   ① 若在 ③「锁后当前读」时已看到 consumed  → reason = not_consumable:consumed
        //   ② 若走到 ⑤ CAS 落败                      → reason = concurrent_consume_lost
        // 两者对外错误码同为 40910（APPROVAL_STATE_CONFLICT），属契约允许的两条路径。
        // 因此不再绑定单一理由，而是闭合校验：恰好一条消费审计、恰好一条拒绝审计、
        // 且该拒绝的理由必须命中上面两个已知值之一（未知理由即失败）。
        assertThat(countAudit("approval_consume")).as("恰好一条消费成功审计").isEqualTo(1);
        assertThat(countRejectAudits()).as("恰好一条拒绝审计").isEqualTo(1);
        int lost = countRejectAudit("concurrent_consume_lost");
        int notConsumable = countRejectAudit("not_consumable:consumed");
        assertThat(lost + notConsumable)
                .as("拒绝理由必须是 concurrent_consume_lost 或 not_consumable:consumed 之一")
                .isEqualTo(1);
    }

    private static void consume(CountDownLatch gate, ApprovalService service, long approvalId,
            ApprovalService.ConsumeCommand cmd, AtomicInteger success, AtomicInteger conflict) {
        try {
            gate.await();
            service.consume(USER, approvalId, cmd);
            success.incrementAndGet();
        } catch (BusinessException ex) {
            if (ex.errorCode() == ApiErrorCode.APPROVAL_STATE_CONFLICT) {
                conflict.incrementAndGet();
            } else {
                throw ex;
            }
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(ex);
        }
    }

    // ------------------------------------------------------------------
    // 拒绝语义与事务边界
    // ------------------------------------------------------------------

    @Test
    @DisplayName("过期审批拒绝：42209，且拒绝审计在独立事务中落库（F-3）")
    void expiredApproval_isRejected_andAudited() {
        Instant expiresAt = CLOCK.instant().plus(Duration.ofMinutes(10));
        Approval approval = serviceA.approve(USER, APP,
                new ApprovalService.ApproveCommand(V2, expiresAt));

        CLOCK.advance(Duration.ofMinutes(11));

        assertThatThrownBy(() -> serviceA.consume(USER, approval.id(),
                new ApprovalService.ConsumeCommand(V2, HASH_V2)))
                .isInstanceOf(BusinessException.class)
                .satisfies(ex -> assertThat(((BusinessException) ex).errorCode())
                        .isEqualTo(ApiErrorCode.APPROVAL_EXPIRED));

        // 被拒绝后审批必须保持"未消费、仍 APPROVED"
        Approval after = serviceA.detail(USER, approval.id());
        assertThat(after.consumedAt()).isNull();
        assertThat(after.status().name()).isEqualTo("APPROVED");

        // F-3 的核心断言：外层事务因 42209 回滚，但这条拒绝审计必须已经独立提交
        assertThat(countRejectAudit("expired")).isEqualTo(1);
    }

    @Test
    @DisplayName("外层事务回滚：审批业务写入回滚，拒绝审计仍存在（REQUIRES_NEW 传播证据）")
    void rejectAudit_survivesOuterRollback() {
        Approval approval = serviceA.approve(USER, APP, new ApprovalService.ApproveCommand(V2, null));
        ApprovalService.ConsumeCommand cmd = new ApprovalService.ConsumeCommand(V2, HASH_V2);
        serviceA.consume(USER, approval.id(), cmd); // 先正常消费一次
        assertThat(countRejectAudit("not_consumable:consumed")).isZero();

        txTemplate.execute(status -> {
            // 外层事务内的"业务写入"标记：与外层同生共死
            jdbc.update("INSERT INTO action_logs (user_id, action, entity_type, entity_id) "
                    + "VALUES (?, 'outer_tx_marker', 'test', 1)", USER);

            // 第二次消费必然被拒（已消费）→ 拒绝审计走 REQUIRES_NEW
            assertThatThrownBy(() -> serviceA.consume(USER, approval.id(), cmd))
                    .isInstanceOf(BusinessException.class)
                    .satisfies(ex -> assertThat(((BusinessException) ex).errorCode())
                            .isEqualTo(ApiErrorCode.APPROVAL_STATE_CONFLICT));

            status.setRollbackOnly();
            return null;
        });

        // 外层写入被回滚
        assertThat(jdbc.queryForObject(
                "SELECT COUNT(*) FROM action_logs WHERE user_id = ? AND action = 'outer_tx_marker'",
                Integer.class, USER)).isZero();
        // 内层（REQUIRES_NEW）的拒绝审计已独立提交，不受外层回滚影响
        assertThat(countRejectAudit("not_consumable:consumed")).isEqualTo(1);
    }

    @Test
    @DisplayName("审计写入失败 → 审批事务整体回滚：approvals 不留残行")
    void auditFailure_rollsBackApproval() {
        FailingAudit.failOnAction = ApprovalAuditRepository.ACTION_APPROVAL_REQUEST;
        assertThatThrownBy(() -> serviceFailingAudit.approve(USER, APP,
                new ApprovalService.ApproveCommand(V2, null)))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("simulated audit write failure");

        assertThat(countAll()).as("审计失败后审批行必须被回滚掉").isZero();
        assertThat(jdbc.queryForObject(
                "SELECT COUNT(*) FROM action_logs WHERE user_id = ?", Integer.class, USER)).isZero();

        // 关闭故障注入后同一调用应成功——证明前面的失败确实来自审计而不是别的偶发原因
        FailingAudit.failOnAction = null;
        Approval ok = serviceFailingAudit.approve(USER, APP,
                new ApprovalService.ApproveCommand(V2, null));
        assertThat(ok.id()).isPositive();
        assertThat(countAll()).isEqualTo(1);
    }

    @Test
    @DisplayName("拒绝审计自身失败：异常向上传播（不吞），审批状态不被错误改变")
    void rejectAuditFailure_propagatesAndKeepsState() {
        Approval approval = serviceA.approve(USER, APP, new ApprovalService.ApproveCommand(V2, null));
        ApprovalService.ConsumeCommand cmd = new ApprovalService.ConsumeCommand(V2, HASH_V2);
        serviceA.consume(USER, approval.id(), cmd);
        assertThat(countAll()).isEqualTo(1);

        FailingAudit.failOnAction = ApprovalAuditRepository.ACTION_APPROVAL_REJECT;

        // 审计失败必须原样抛出，不能被吞成 40910，也不能"审计失败但业务照过"
        assertThatThrownBy(() -> serviceFailingAudit.consume(USER, approval.id(), cmd))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("simulated audit write failure");

        FailingAudit.failOnAction = null;

        // 状态未被错误改变：仍是一条已消费记录，没有新增行
        assertThat(countAll()).isEqualTo(1);
        assertThat(serviceA.detail(USER, approval.id()).status().name()).isEqualTo("CONSUMED");
        assertThat(countRejectAudit("not_consumable:consumed")).isZero();
    }

    @Test
    @DisplayName("行锁等待验证：另一连接持有 applications 行锁时，approve 必须阻塞到锁释放")
    void approve_blocksOnApplicationRowLock() throws Exception {
        CountDownLatch started = new CountDownLatch(1);
        ExecutorService pool = Executors.newSingleThreadExecutor();
        Connection holder = null;
        try {
            holder = openConnection();
            holder.setAutoCommit(false);
            // 模拟另一个事务（另一条连接）已锁住父记录
            try (var ps = holder.prepareStatement(
                    "SELECT id FROM applications WHERE user_id = ? AND id = ? FOR UPDATE")) {
                ps.setLong(1, USER);
                ps.setLong(2, APP);
                try (var rs = ps.executeQuery()) {
                    assertThat(rs.next()).isTrue();
                }
            }

            Future<Approval> future = pool.submit(() -> {
                started.countDown();
                // 当前版本是 V2（N-1 之后 V1 会被 42210 拒绝，测不到"阻塞"这一层）
                return serviceA.approve(USER, APP, new ApprovalService.ApproveCommand(V2, null));
            });

            assertThat(started.await(5, TimeUnit.SECONDS)).isTrue();
            long begin = System.nanoTime();
            Thread.sleep(800);
            long waitedMs = (System.nanoTime() - begin) / 1_000_000;
            assertThat(future.isDone()).as("锁未释放时 approve 必须处于等待状态").isFalse();
            assertThat(waitedMs).isGreaterThanOrEqualTo(700);

            holder.commit();

            Approval done = future.get(20, TimeUnit.SECONDS);
            assertThat(done.id()).isPositive();
            assertThat(countApproved()).isEqualTo(1);
        } finally {
            if (holder != null) {
                try {
                    holder.rollback();
                } catch (Exception ignored) {
                    // 已提交或已关闭
                }
                holder.close();
            }
            closePool(pool);
        }
    }

    // ------------------------------------------------------------------
    // 重新批准语义（E.7-F-F-B / D-FF-01：方案 A）
    // ------------------------------------------------------------------

    @Test
    @DisplayName("A｜VOIDED 后重批：40911，数据库仍只有原记录、原状态不变")
    void reapproveVoidedVersionRejected() {
        // 必须是当前版本 V2：N-1 之后对"非当前版本"首批准会先被 42210 拦掉
        Approval a1 = serviceA.approve(USER, APP, new ApprovalService.ApproveCommand(V2, null));
        serviceA.voidApproval(USER, a1.id());
        assertThat(serviceA.detail(USER, a1.id()).status().name()).isEqualTo("VOIDED");

        assertThatThrownBy(() -> serviceA.approve(USER, APP,
                new ApprovalService.ApproveCommand(V2, null)))
                .isInstanceOf(BusinessException.class)
                .satisfies(ex -> assertThat(((BusinessException) ex).errorCode())
                        .isEqualTo(ApiErrorCode.APPROVAL_VERSION_ALREADY_TERMINAL));

        assertThat(countAll()).as("不得新增审批行").isEqualTo(1);
        assertThat(serviceA.detail(USER, a1.id()).status().name()).isEqualTo("VOIDED");
        assertThat(countReapprovalRejectedAudit()).isEqualTo(1);
    }

    @Test
    @DisplayName("B｜新版本取代后重批旧版本：40911，A1/A2 状态均不变")
    void reapproveSupersededVersionRejected() throws Exception {
        // N-1 之后无法"先批准 V1 再批准 V2"（V1 一开始就不是当前版本），
        // 因此用真实 SQL 直接构造"V1 曾被批准"的历史（模拟它在过去是当前版本时被批准），
        // 再让 V2 成为新的当前版本并把 V1 作废。
        long a1Id;
        try (Connection seedConn = openConnection();
                PreparedStatement ps = seedConn.prepareStatement(
                        "INSERT INTO approvals (user_id, application_id, application_version_id, "
                                + "content_type, content_hash, version_no, status, approved_at, "
                                + "approved_by, created_at) "
                                + "VALUES (?, ?, ?, 'cover', ?, 1, 'approved', NOW(), ?, NOW())",
                        PreparedStatement.RETURN_GENERATED_KEYS)) {
            ps.setLong(1, USER);
            ps.setLong(2, APP);
            ps.setLong(3, V1);
            ps.setString(4, HASH_V1);
            ps.setLong(5, USER);
            ps.executeUpdate();
            try (ResultSet keys = ps.getGeneratedKeys()) {
                assertThat(keys.next()).isTrue();
                a1Id = keys.getLong(1);
            }
        }

        Approval a2 = serviceA.approve(USER, APP, new ApprovalService.ApproveCommand(V2, null));
        assertThat(serviceA.detail(USER, a1Id).status().name()).isEqualTo("VOIDED");
        assertThat(serviceA.detail(USER, a2.id()).status().name()).isEqualTo("APPROVED");

        assertThatThrownBy(() -> serviceA.approve(USER, APP,
                new ApprovalService.ApproveCommand(V1, null)))
                .isInstanceOf(BusinessException.class)
                .satisfies(ex -> assertThat(((BusinessException) ex).errorCode())
                        .isEqualTo(ApiErrorCode.APPROVAL_VERSION_ALREADY_TERMINAL));

        // 关键：被拒的那次**没有**把 A2 作废掉（拒绝对现有审批零副作用）
        assertThat(serviceA.detail(USER, a1Id).status().name()).isEqualTo("VOIDED");
        assertThat(serviceA.detail(USER, a2.id()).status().name()).isEqualTo("APPROVED");
        assertThat(countAll()).isEqualTo(2);
        assertThat(countApproved()).isEqualTo(1);
        assertThat(countReapprovalRejectedAudit()).isEqualTo(1);
    }

    @Test
    @DisplayName("C｜CONSUMED 后重批：40911，不创建新记录")
    void reapproveConsumedVersionRejected() {
        Approval a1 = serviceA.approve(USER, APP, new ApprovalService.ApproveCommand(V2, null));
        serviceA.consume(USER, a1.id(), new ApprovalService.ConsumeCommand(V2, HASH_V2));
        assertThat(serviceA.detail(USER, a1.id()).status().name()).isEqualTo("CONSUMED");

        assertThatThrownBy(() -> serviceA.approve(USER, APP,
                new ApprovalService.ApproveCommand(V2, null)))
                .isInstanceOf(BusinessException.class)
                .satisfies(ex -> assertThat(((BusinessException) ex).errorCode())
                        .isEqualTo(ApiErrorCode.APPROVAL_VERSION_ALREADY_TERMINAL));

        assertThat(countAll()).isEqualTo(1);
        assertThat(serviceA.detail(USER, a1.id()).status().name()).isEqualTo("CONSUMED");
        assertThat(jdbc.queryForObject(
                "SELECT COUNT(*) FROM action_logs WHERE user_id = ? "
                        + "AND action = 'approval_reapproval_rejected' "
                        + "AND JSON_UNQUOTE(JSON_EXTRACT(after_json, '$.reason')) LIKE '%originalStatus=consumed%'",
                Integer.class, USER)).isEqualTo(1);
    }

    @Test
    @DisplayName("D｜两连接并发重批同一 VOIDED 版本：两边都得到 40911，无新记录、无 1062")
    void concurrentReapproveVoided_bothRejected() throws Exception {
        Approval a1 = serviceA.approve(USER, APP, new ApprovalService.ApproveCommand(V2, null));
        serviceA.voidApproval(USER, a1.id());

        AtomicInteger rejected = new AtomicInteger();
        AtomicInteger unexpected = new AtomicInteger();
        CountDownLatch gate = new CountDownLatch(1);
        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            List<Future<?>> futures = List.of(
                    pool.submit(() -> tryReapprove(gate, serviceA, rejected, unexpected)),
                    pool.submit(() -> tryReapprove(gate, serviceB, rejected, unexpected)));
            gate.countDown();
            // S-1：逐个等待（某个失败也继续等其余），避免遗留线程污染下一个用例。
            awaitAll(futures);
        } finally {
            closePool(pool);
        }

        assertThat(rejected.get()).as("两个请求都必须得到 40911").isEqualTo(2);
        assertThat(unexpected.get()).as("不得出现 1062/500 等未预期结果").isZero();
        assertThat(countAll()).as("不得新增审批行").isEqualTo(1);
        assertThat(countReapprovalRejectedAudit()).isEqualTo(2);
    }

    private static void tryReapprove(CountDownLatch gate, ApprovalService service,
            AtomicInteger rejected, AtomicInteger unexpected) {
        try {
            gate.await();
            service.approve(USER, APP, new ApprovalService.ApproveCommand(V2, null));
            unexpected.incrementAndGet(); // 不该成功
        } catch (BusinessException ex) {
            if (ex.errorCode() == ApiErrorCode.APPROVAL_VERSION_ALREADY_TERMINAL) {
                rejected.incrementAndGet();
            } else {
                unexpected.incrementAndGet();
            }
        } catch (Exception ex) {
            unexpected.incrementAndGet();
        }
    }

    @Test
    @DisplayName("E｜重批拒绝审计走独立事务：外层事务回滚后审计仍在")
    void reapprovalRejectedAudit_survivesOuterRollback() {
        Approval a1 = serviceA.approve(USER, APP, new ApprovalService.ApproveCommand(V2, null));
        serviceA.voidApproval(USER, a1.id());

        txTemplate.execute(status -> {
            jdbc.update("INSERT INTO action_logs (user_id, action, entity_type, entity_id) "
                    + "VALUES (?, 'outer_tx_marker_rr', 'test', 1)", USER);

            assertThatThrownBy(() -> serviceA.approve(USER, APP,
                    new ApprovalService.ApproveCommand(V2, null)))
                    .isInstanceOf(BusinessException.class);

            status.setRollbackOnly();
            return null;
        });

        // 外层写入回滚
        assertThat(jdbc.queryForObject(
                "SELECT COUNT(*) FROM action_logs WHERE user_id = ? AND action = 'outer_tx_marker_rr'",
                Integer.class, USER)).isZero();
        // 拒绝审计（REQUIRES_NEW）已独立提交
        assertThat(countReapprovalRejectedAudit()).isEqualTo(1);
        assertThat(countAll()).isEqualTo(1);
    }

    @Test
    @DisplayName("F｜当前 APPROVED 重复批准：返回同一 id，只有一行，不产生拒绝审计")
    void reapproveApproved_isIdempotent() {
        Approval first = serviceA.approve(USER, APP, new ApprovalService.ApproveCommand(V2, null));
        Approval again = serviceB.approve(USER, APP, new ApprovalService.ApproveCommand(V2, null));

        assertThat(again.id()).isEqualTo(first.id());
        assertThat(countAll()).isEqualTo(1);
        assertThat(countApproved()).isEqualTo(1);
        assertThat(countReapprovalRejectedAudit()).isZero();
    }

    // ------------------------------------------------------------------
    // E.10-C：版本水位（N-1 批准侧 / N-2 消费侧）——真实 MySQL 才可验证
    // ------------------------------------------------------------------

    private static final long V3 = 903L;

    /** 以独立连接插入"更高版本"（version_no=3），不提交，返回该连接（调用方负责提交/回滚）。 */
    private Connection insertVersion3WithoutCommit() throws Exception {
        Connection holder = openConnection();
        holder.setAutoCommit(false);
        try (PreparedStatement ps = holder.prepareStatement(
                "INSERT INTO application_versions (id, user_id, application_id, version_no, kind, "
                        + "content_json, content_hash, cause, created_at) "
                        + "VALUES (?, ?, ?, 3, 'cover', '{\"text\":\"v3\"}', ?, 'user_edit', NOW())")) {
            ps.setLong(1, V3);
            ps.setLong(2, USER);
            ps.setLong(3, APP);
            ps.setString(4, "c".repeat(64));
            ps.executeUpdate();
        }
        return holder;
    }

    @Test
    @DisplayName("E.10-C / N-1 批准非当前版本（库里已有更高 version_no）：42210，零审批行")
    void approveStaleVersion_rejected() {
        // seed 里 V1(version_no=1) 与 V2(2) 同 kind，V2 是当前版本
        assertThatThrownBy(() -> serviceA.approve(USER, APP,
                new ApprovalService.ApproveCommand(V1, null)))
                .isInstanceOf(BusinessException.class)
                .satisfies(ex -> assertThat(((BusinessException) ex).errorCode())
                        .isEqualTo(ApiErrorCode.APPROVAL_SUPERSEDED));

        assertThat(countAll()).isZero();
        assertThat(countRejectAuditPrefix("not_current_version")).isEqualTo(1);
    }

    @Test
    @DisplayName("E.10-C / N-1 时序：并发插入更高版本未提交时，批准被阻塞；提交后看到新水位并 42210")
    void approveWaitsForConcurrentVersionInsert_thenRejects() throws Exception {
        ExecutorService pool = Executors.newSingleThreadExecutor();
        Connection holder = null;
        try {
            holder = insertVersion3WithoutCommit();

            CountDownLatch started = new CountDownLatch(1);
            Future<Approval> waiting = pool.submit(() -> {
                started.countDown();
                return serviceA.approve(USER, APP, new ApprovalService.ApproveCommand(V2, null));
            });
            assertThat(started.await(5, TimeUnit.SECONDS)).isTrue();
            Thread.sleep(600);
            assertThat(waiting.isDone())
                    .as("更高版本未提交时，批准必须等待（当前读的间隙锁）").isFalse();

            holder.commit();

            assertThatThrownBy(() -> waiting.get(20, TimeUnit.SECONDS))
                    .hasCauseInstanceOf(BusinessException.class)
                    .satisfies(ex -> assertThat(((BusinessException) ex.getCause()).errorCode())
                            .isEqualTo(ApiErrorCode.APPROVAL_SUPERSEDED));
            assertThat(countAll()).as("不得批准已过时版本").isZero();
        } finally {
            if (holder != null) {
                try {
                    holder.rollback();
                } catch (Exception ignored) {
                    // 已提交或已关闭
                }
                holder.close();
            }
            closePool(pool);
        }
    }

    @Test
    @DisplayName("E.10-C / N-2 时序：消费期间并发插入更高版本未提交 → 消费阻塞；提交后看到新水位并 42210")
    void consumeWaitsForConcurrentVersionInsert_thenRejects() throws Exception {
        Approval approval = serviceA.approve(USER, APP,
                new ApprovalService.ApproveCommand(V2, null));

        ExecutorService pool = Executors.newSingleThreadExecutor();
        Connection holder = null;
        try {
            holder = insertVersion3WithoutCommit();

            CountDownLatch started = new CountDownLatch(1);
            Future<Approval> waiting = pool.submit(() -> {
                started.countDown();
                return serviceA.consume(USER, approval.id(),
                        new ApprovalService.ConsumeCommand(V2, HASH_V2));
            });
            assertThat(started.await(5, TimeUnit.SECONDS)).isTrue();
            Thread.sleep(600);
            assertThat(waiting.isDone())
                    .as("更高版本未提交时，消费必须等待（父行锁 + 当前读）").isFalse();

            holder.commit();

            assertThatThrownBy(() -> waiting.get(20, TimeUnit.SECONDS))
                    .hasCauseInstanceOf(BusinessException.class)
                    .satisfies(ex -> assertThat(((BusinessException) ex.getCause()).errorCode())
                            .isEqualTo(ApiErrorCode.APPROVAL_SUPERSEDED));
            // 审批必须保持未消费
            assertThat(serviceA.detail(USER, approval.id()).status().name()).isEqualTo("APPROVED");
            assertThat(serviceA.detail(USER, approval.id()).consumedAt()).isNull();
        } finally {
            if (holder != null) {
                try {
                    holder.rollback();
                } catch (Exception ignored) {
                    // 已提交或已关闭
                }
                holder.close();
            }
            closePool(pool);
        }
    }

    // ------------------------------------------------------------------
    // 辅助
    // ------------------------------------------------------------------

    /** 重新批准被拒的审计条数（E.7-F-F-B 新增事件类型）。 */
    private static int countReapprovalRejectedAudit() {
        return jdbc.queryForObject(
                "SELECT COUNT(*) FROM action_logs WHERE user_id = ? "
                        + "AND action = 'approval_reapproval_rejected'",
                Integer.class, USER);
    }

    private static int countApproved() {
        return jdbc.queryForObject(
                "SELECT COUNT(*) FROM approvals WHERE user_id = ? AND status = 'approved'",
                Integer.class, USER);
    }

    private static int countAll() {
        return jdbc.queryForObject(
                "SELECT COUNT(*) FROM approvals WHERE user_id = ?", Integer.class, USER);
    }

    // ------------------------------------------------------------------
    // S-1：并发测试的线程生命周期收口
    // ------------------------------------------------------------------

    /**
     * 等待<b>全部</b>已提交的 Future，且某个失败不会跳过其余等待。
     *
     * <p>旧写法的缺陷：{@code a.get(); b.get();} 中 a 一旦抛错就跳到 finally，
     * b 的工作线程可能仍在执行 {@code approve}/{@code consume}，其事务在测试方法返回后
     * 才提交，写下的 {@code action_logs} 会让下一个用例 {@code @BeforeEach} 的
     * {@code DELETE FROM users} 撞上 {@code fk_action_logs_user}。
     *
     * <p>语义保持：仍以 20s 为单次等待上限；仍把第一个失败原样抛出（{@link ExecutionException}
     * 不变，调用方据此断言 42210/40910 等业务异常）；中断则恢复中断标志并立即上抛。
     */
    private static void awaitAll(List<? extends Future<?>> futures) throws Exception {
        awaitAllCore(futures);
    }

    /** 需要取回结果的场景（两个 Future 都成功）：返回顺序与入参一致。 */
    @SuppressWarnings("unchecked")
    private static <T> List<T> awaitResults(List<Future<T>> futures) throws Exception {
        return (List<T>) awaitAllCore(futures);
    }

    private static List<Object> awaitAllCore(List<? extends Future<?>> futures) throws Exception {
        List<Object> results = new ArrayList<>(futures.size());
        Exception firstFailure = null;
        for (Future<?> future : futures) {
            try {
                results.add(future.get(20, TimeUnit.SECONDS));
            } catch (ExecutionException ex) {
                results.add(null);
                if (firstFailure == null) {
                    firstFailure = ex;
                }
            } catch (TimeoutException ex) {
                results.add(null);
                if (firstFailure == null) {
                    firstFailure = ex;
                }
            } catch (InterruptedException ex) {
                Thread.currentThread().interrupt();
                throw ex;
            }
        }
        if (firstFailure != null) {
            throw firstFailure;
        }
        return results;
    }

    /**
     * 关闭线程池并<b>等待其真正终止</b>（S-1 / S-1-R）。
     *
     * <h2>三条路径</h2>
     * <ol>
     *   <li><b>正常</b>：{@code shutdown()} → 在阶段一预算内终止 → 返回；</li>
     *   <li><b>阶段一超时</b>：{@code shutdownNow()} → 用<b>剩余</b>预算继续等 → 终止才返回；</li>
     *   <li><b>被中断</b>：记录中断、{@code shutdownNow()}，用<b>同一绝对截止期限</b>继续等；
     *       再次被中断同样只记录不放弃；退出前恢复中断标志。</li>
     * </ol>
     *
     * <h2>为什么不会因重复中断无限延长</h2>
     * <p>等待使用<b>绝对截止时间</b>（{@code deadline = 进入方法时刻 + 预算}），每次
     * {@code awaitTermination} 只拿"剩余时间"。{@code InterruptedException} 只会让本轮等待提前结束，
     * 不会重置 deadline，因此无论被中断多少次，总耗时都不超过一个预算。
     *
     * <h2>失败语义</h2>
     * <p>预算耗尽仍未终止：<b>先</b>把不安全状态写入静态标记（阻断后续 cleanup），<b>再</b>抛
     * {@link AssertionError}。{@code shutdownNow()} 不被当作"已终止"的证据——只有
     * {@code awaitTermination} 返回 true 或 {@code isTerminated()} 为真才算。
     */
    private static void closePool(ExecutorService pool) {
        pool.shutdown();
        long deadline = System.nanoTime() + TERMINATION_BUDGET_NANOS;
        boolean[] interrupted = {false};
        try {
            long phaseOneDeadline = Math.min(System.nanoTime() + TERMINATION_BUDGET_NANOS / 2, deadline);
            if (awaitTerminationUntil(pool, phaseOneDeadline, interrupted)) {
                return;
            }
            pool.shutdownNow();
            if (awaitTerminationUntil(pool, deadline, interrupted)) {
                return;
            }
        } finally {
            if (interrupted[0]) {
                Thread.currentThread().interrupt();
            }
        }
        failUnsafeTermination(pool);
    }

    /**
     * 在<b>绝对截止时间</b>前反复等待终止；中断只记录不放弃（标志已由异常清除）。
     *
     * @return 是否确认终止（到期未终止则返回 {@code isTerminated()}）
     */
    private static boolean awaitTerminationUntil(
            ExecutorService pool, long deadlineNanos, boolean[] interrupted) {
        while (true) {
            long remaining = deadlineNanos - System.nanoTime();
            if (remaining <= 0) {
                return pool.isTerminated();
            }
            try {
                if (pool.awaitTermination(remaining, TimeUnit.NANOSECONDS)) {
                    return true;
                }
            } catch (InterruptedException ex) {
                interrupted[0] = true;
            }
        }
    }

    /** 记录不安全状态（供后续 cleanup 拦截）后显式失败。 */
    private static void failUnsafeTermination(ExecutorService pool) {
        String reason = "线程池在 " + TimeUnit.NANOSECONDS.toSeconds(TERMINATION_BUDGET_NANOS)
                + "s 总预算内未确认终止（" + poolDiagnostics(pool) + "）";
        UNSAFE_CLEANUP.compareAndSet(null, reason);
        throw new AssertionError("线程池未在限定时间内终止，已阻断后续数据库 cleanup：" + reason);
    }

    /** 线程池诊断：是否已关闭/终止，以及（若是线程池执行器）池大小、活跃数、队列长度。 */
    private static String poolDiagnostics(ExecutorService pool) {
        StringBuilder sb = new StringBuilder()
                .append("isShutdown=").append(pool.isShutdown())
                .append(", isTerminated=").append(pool.isTerminated());
        if (pool instanceof ThreadPoolExecutor executor) {
            sb.append(", poolSize=").append(executor.getPoolSize())
                    .append(", activeCount=").append(executor.getActiveCount())
                    .append(", queueSize=").append(executor.getQueue().size());
        }
        return sb.toString();
    }

    /** 拒绝审计计数：action_logs 没有独立 reason 列，原因在 after_json 里。 */
    private static int countRejectAudit(String reason) {
        return jdbc.queryForObject(
                "SELECT COUNT(*) FROM action_logs WHERE user_id = ? AND action = 'approval_reject' "
                        + "AND JSON_UNQUOTE(JSON_EXTRACT(after_json, '$.reason')) = ?",
                Integer.class, USER, reason);
    }

    /** 按动作名计数（E.19-B2-R2：确认"消费成功审计恰好一条"，防止重复消费）。 */
    private static int countAudit(String action) {
        return jdbc.queryForObject(
                "SELECT COUNT(*) FROM action_logs WHERE user_id = ? AND action = ?",
                Integer.class, USER, action);
    }

    /** 拒绝审计总数（不限理由），与两个已知理由计数配合，闭合排除"未知理由"。 */
    private static int countRejectAudits() {
        return jdbc.queryForObject(
                "SELECT COUNT(*) FROM action_logs WHERE user_id = ? AND action = 'approval_reject'",
                Integer.class, USER);
    }

    /** 按 reason 前缀计数（E.10-C：not_current_version 的载荷带上下文键值对）。 */
    private static int countRejectAuditPrefix(String prefix) {
        return jdbc.queryForObject(
                "SELECT COUNT(*) FROM action_logs WHERE user_id = ? AND action = 'approval_reject' "
                        + "AND JSON_UNQUOTE(JSON_EXTRACT(after_json, '$.reason')) LIKE ?",
                Integer.class, USER, prefix + "%");
    }

    /**
     * 真实数据库连接串（E.7-F-F-B）。
     *
     * <p><b>库名硬编码为 {@code jobpilot_test}</b>：本类会写入夹具与审批数据，
     * 绝不能落到业务库 {@code jobpilot}。与 {@code JdbcClaimRepositoryTest} /
     * {@code JdbcJobMatchRepositoryTest} 使用同一个独立测试库（已迁移 V1–V18）。
     * 只有 host/port 允许用环境变量覆盖，库名不接受任何覆盖。
     */
    private static DataSource newDataSource() {
        return TestDatabases.dataSource();
    }

    private static Connection openConnection() throws Exception {
        return TestDatabases.openConnection();
    }
}
