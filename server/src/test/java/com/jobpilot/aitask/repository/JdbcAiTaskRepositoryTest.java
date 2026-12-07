package com.jobpilot.aitask.repository;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;

import com.jobpilot.aitask.config.AiTaskProperties;
import com.jobpilot.aitask.domain.AiTask;
import com.jobpilot.aitask.domain.AiTaskStatus;
import com.jobpilot.aitask.domain.AiTaskType;
import com.jobpilot.aitask.handler.AiTaskHandler;
import com.jobpilot.aitask.service.AiTaskService;
import com.jobpilot.aitask.worker.AiTaskExecutionService;
import com.jobpilot.aitask.worker.AiTaskWorker;
import com.jobpilot.testsupport.TestDatabases;
import com.jobpilot.user.repository.JdbcUserRepository;
import com.jobpilot.user.repository.UserRepository;

/**
 * {@link JdbcAiTaskRepository} 的真实 MySQL 集成测试（MVP #13）。
 *
 * <p>连接目标由 {@link TestDatabases} 强制：端口 3308 白名单 + 实例指纹
 * （库名 / @@port / server_uuid）。未配置 {@code DB_PORT} 或实例不可达时整类
 * SKIPPED；配置了非法值仍 fail-closed。
 *
 * <p>数据隔离：每个测试方法创建独立用户（唯一邮箱），{@code @AfterEach} 只删除
 * 本轮创建的 {@code ai_tasks} 与用户行，不触碰既有夹具或其他用户数据。
 *
 * <p>覆盖：幂等入队、原子领取、fencing 完成、失败重试 0..3、租约过期回收、
 * worker + JDBC 端到端、租户隔离。
 */
class JdbcAiTaskRepositoryTest {

    private static final String RUN_ID = DateTimeFormatter.ofPattern("yyyyMMddHHmmss")
            .withZone(ZoneOffset.UTC).format(Instant.now());

    private static final AtomicInteger METHOD_SEQ = new AtomicInteger();

    private static JdbcTemplate jdbc;

    private static UserRepository users;

    private static JdbcAiTaskRepository repository;

    private static MutableClock clock;

    private long userId;

    @BeforeAll
    static void setUpClass() {
        if (!TestDatabases.reachable()) {
            return;
        }
        jdbc = new JdbcTemplate(TestDatabases.dataSource());
        users = new JdbcUserRepository(jdbc);
        clock = new MutableClock(Instant.parse("2026-12-06T12:00:00Z"));
        repository = new JdbcAiTaskRepository(jdbc, clock);
    }

    @BeforeEach
    void setUp() {
        assumeTrue(TestDatabases.reachable(),
                "NOT_RUN/BLOCKED：需要真实测试库（3308 / jobpilot_test / V21）");
        int methodNo = METHOD_SEQ.incrementAndGet();
        var user = users.insert(
                "aitask-" + RUN_ID + "-" + methodNo + "@example.test",
                "AI TASK TEST " + RUN_ID + " #" + methodNo,
                "aitask-test-placeholder-not-a-credential");
        userId = user.id();
    }

    @AfterEach
    void tearDown() {
        if (userId <= 0) {
            return;
        }
        jdbc.update("DELETE FROM ai_tasks WHERE user_id = ?", userId);
        jdbc.update("DELETE FROM users WHERE id = ?", userId);
    }

    @Test
    @DisplayName("按类型列出：只返回当前用户的 fact_extraction，新→旧")
    void listByUserIdAndTypeIsScoped() {
        AiTask first = enqueue("k-type-1");
        AiTask second = enqueue("k-type-2");

        List<AiTask> tasks = repository.listByUserIdAndType(
                userId, AiTaskType.FACT_EXTRACTION, 10);

        assertThat(tasks).extracting(AiTask::id)
                .containsExactly(second.id(), first.id());
    }

    @Test
    @DisplayName("幂等入队 + 领取 + 完成（真实 MySQL 条件 UPDATE）")
    void enqueueIsIdempotentAndClaimComplete() {
        AiTask first = enqueue("k-complete");
        AiTask second = enqueue("k-complete");
        assertThat(second.id()).isEqualTo(first.id());

        AiTask running = repository.claimNext("w-jdbc", clock.instant(), 60).orElseThrow();
        assertThat(running.id()).isEqualTo(first.id());
        assertThat(running.status()).isEqualTo(AiTaskStatus.RUNNING);
        assertThat(running.leaseGeneration()).isEqualTo(1);

        assertThat(repository.markCompleted(
                running.id(), "w-jdbc", running.leaseGeneration(),
                "{\"ok\":true}", clock.instant())).isTrue();

        AiTask done = reload(first.id());
        assertThat(done.status()).isEqualTo(AiTaskStatus.COMPLETED);
        // MySQL JSON 列会规范化空白，按 JSON 语义比较
        assertThat(done.resultJson().replace(" ", "")).isEqualTo("{\"ok\":true}");
        assertThat(done.finishedAt()).isNotNull();
    }

    @Test
    @DisplayName("失败重试 0..3：第 4 次失败直接 failed，不再排队")
    void retryLimitIsThree() {
        AiTask task = enqueue("k-retry");
        Instant now = clock.instant();
        for (int attempt = 1; attempt <= 4; attempt++) {
            AiTask running = repository.claimNext("w-jdbc", now, 60).orElseThrow();
            assertThat(repository.markFailedOrRetried(
                    running, "w-jdbc", "boom", 3, now)).isTrue();
            AiTask reloaded = reload(task.id());
            if (attempt < 4) {
                assertThat(reloaded.status()).isEqualTo(AiTaskStatus.QUEUED);
                assertThat(reloaded.retryCount()).isEqualTo(attempt);
            } else {
                assertThat(reloaded.status()).isEqualTo(AiTaskStatus.FAILED);
                assertThat(reloaded.retryCount()).isEqualTo(3);
            }
            now = now.plusSeconds(30);
        }
        assertThat(repository.claimNext("w-jdbc", now.plusSeconds(300), 60)).isEmpty();
    }

    @Test
    @DisplayName("租约过期回收：queued 且 retry_count+1")
    void reclaimExpiredLease() {
        AiTask task = enqueue("k-reclaim");
        repository.claimNext("w-jdbc", clock.instant(), 60).orElseThrow();

        int reclaimed = repository.reclaimExpired(clock.instant().plusSeconds(61), 3);

        assertThat(reclaimed).isEqualTo(1);
        AiTask reloaded = reload(task.id());
        assertThat(reloaded.status()).isEqualTo(AiTaskStatus.QUEUED);
        assertThat(reloaded.retryCount()).isEqualTo(1);
        assertThat(reloaded.errorCode()).isEqualTo("lease_expired");
        assertThat(reloaded.lockedBy()).isNull();
    }

    @Test
    @DisplayName("fencing：错误 worker / 旧代次不能写入完成态")
    void completionRequiresOwnership() {
        AiTask task = enqueue("k-fencing");
        AiTask running = repository.claimNext("w-jdbc", clock.instant(), 60).orElseThrow();

        assertThat(repository.markCompleted(
                running.id(), "other-worker", running.leaseGeneration(),
                "{}", clock.instant())).isFalse();
        assertThat(repository.markCompleted(
                running.id(), "w-jdbc", running.leaseGeneration() + 1,
                "{}", clock.instant())).isFalse();
        assertThat(reload(task.id()).status()).isEqualTo(AiTaskStatus.RUNNING);
    }

    @Test
    @DisplayName("worker + JDBC 端到端：入队 → 领取 → 执行 → completed")
    void workerEndToEnd() {
        AiTaskService service = new AiTaskService(repository);
        AiTaskProperties properties = new AiTaskProperties();
        AiTaskExecutionService execution = new AiTaskExecutionService(
                repository, List.of(new StubHandler()), clock, properties.getMaxRetries());
        AiTaskWorker worker = new AiTaskWorker(repository, execution, properties, clock);

        AiTaskService.TaskView enqueued = service.enqueueFactExtraction(userId, 1, 2);
        assertThat(worker.pollOnce()).isEqualTo(1);

        AiTask done = reload(enqueued.taskId());
        assertThat(done.status()).isEqualTo(AiTaskStatus.COMPLETED);
        assertThat(done.resultJson().replace(" ", "")).isEqualTo("{\"ok\":true}");
    }

    @Test
    @DisplayName("租户隔离：跨用户不可读")
    void tenantIsolation() {
        AiTask task = enqueue("k-isolation");
        assertThat(repository.findByIdAndUserId(task.id(), userId + 1_000_000)).isEmpty();
    }

    private AiTask enqueue(String key) {
        return repository.enqueue(userId, AiTaskType.FACT_EXTRACTION, key,
                "{\"resumeId\":1,\"resumeVersionId\":2}");
    }

    private AiTask reload(long id) {
        return repository.findByIdAndUserId(id, userId).orElseThrow();
    }

    private static final class StubHandler implements AiTaskHandler {

        @Override
        public AiTaskType type() {
            return AiTaskType.FACT_EXTRACTION;
        }

        @Override
        public String execute(AiTask task) {
            return "{\"ok\":true}";
        }
    }

    private static final class MutableClock extends Clock {

        private final Instant instant;

        private MutableClock(Instant instant) {
            this.instant = instant;
        }

        @Override
        public Instant instant() {
            return instant;
        }

        @Override
        public ZoneId getZone() {
            return ZoneOffset.UTC;
        }

        @Override
        public Clock withZone(ZoneId zone) {
            return this;
        }
    }
}
