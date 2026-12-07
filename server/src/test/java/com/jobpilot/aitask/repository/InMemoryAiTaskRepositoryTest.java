package com.jobpilot.aitask.repository;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import com.jobpilot.aitask.domain.AiTask;
import com.jobpilot.aitask.domain.AiTaskStatus;
import com.jobpilot.aitask.domain.AiTaskType;

/**
 * 异步任务内存仓储测试（MVP #13）：幂等入队、原子领取、fencing 完成/失败、
 * 退避、0..3 重试上限、租约回收与正常停机释放。
 */
class InMemoryAiTaskRepositoryTest {

    private static final long USER = 7L;

    private static final long OTHER = 8L;

    private static final Instant NOW = Instant.parse("2026-12-06T10:00:00Z");

    private static final Clock CLOCK = Clock.fixed(NOW, ZoneOffset.UTC);

    private static final String PAYLOAD = "{\"resumeId\":1,\"resumeVersionId\":2}";

    private InMemoryAiTaskRepository repository;

    @BeforeEach
    void setUp() {
        repository = new InMemoryAiTaskRepository(CLOCK);
    }

    @Test
    @DisplayName("幂等入队：同一 user + key 返回同一任务；不同用户互不影响")
    void enqueueIsIdempotentPerUser() {
        AiTask first = enqueue(USER, "k1");
        AiTask second = enqueue(USER, "k1");
        AiTask other = enqueue(OTHER, "k1");

        assertThat(second.id()).isEqualTo(first.id());
        assertThat(other.id()).isNotEqualTo(first.id());
        assertThat(first.status()).isEqualTo(AiTaskStatus.QUEUED);
        assertThat(first.retryCount()).isZero();
    }

    @Test
    @DisplayName("按类型列出：新→旧、限额、按用户隔离")
    void listByUserIdAndTypeIsOrderedAndScoped() {
        AiTask first = enqueue(USER, "k1");
        AiTask second = enqueue(USER, "k2");
        enqueue(OTHER, "k1");

        List<AiTask> tasks = repository.listByUserIdAndType(
                USER, AiTaskType.FACT_EXTRACTION, 1);

        assertThat(tasks).hasSize(1);
        assertThat(tasks.get(0).id()).isEqualTo(second.id());
        assertThat(tasks.get(0).id()).isNotEqualTo(first.id());
    }

    @Test
    @DisplayName("领取：queued → running，带 locked_by / 租约 / 代次 +1；不可重复领取")
    void claimMovesToRunningWithLease() {
        AiTask task = enqueue(USER, "k1");

        Optional<AiTask> claimed = repository.claimNext("w1", NOW, 60);

        assertThat(claimed).isPresent();
        AiTask running = claimed.get();
        assertThat(running.id()).isEqualTo(task.id());
        assertThat(running.status()).isEqualTo(AiTaskStatus.RUNNING);
        assertThat(running.lockedBy()).isEqualTo("w1");
        assertThat(running.leaseUntil()).isEqualTo(NOW.plusSeconds(60));
        assertThat(running.leaseGeneration()).isEqualTo(1);
        assertThat(running.startedAt()).isEqualTo(NOW);
        assertThat(repository.claimNext("w2", NOW, 60)).isEmpty();
    }

    @Test
    @DisplayName("完成：必须匹配 worker + 代次；重复完成返回 false")
    void completeRequiresOwnership() {
        AiTask task = enqueue(USER, "k1");
        AiTask running = repository.claimNext("w1", NOW, 60).orElseThrow();

        assertThat(repository.markCompleted(
                running.id(), "w2", running.leaseGeneration(), "{}", NOW)).isFalse();
        assertThat(repository.markCompleted(
                running.id(), "w1", running.leaseGeneration() + 1, "{}", NOW)).isFalse();
        assertThat(repository.markCompleted(
                running.id(), "w1", running.leaseGeneration(), "{\"ok\":true}", NOW)).isTrue();
        assertThat(repository.markCompleted(
                running.id(), "w1", running.leaseGeneration(), "{}", NOW)).isFalse();

        AiTask reloaded = reload(task.id());
        assertThat(reloaded.status()).isEqualTo(AiTaskStatus.COMPLETED);
        assertThat(reloaded.resultJson()).isEqualTo("{\"ok\":true}");
        assertThat(reloaded.finishedAt()).isEqualTo(NOW);
        assertThat(reloaded.lockedBy()).isNull();
    }

    @Test
    @DisplayName("失败重试：retry_count+1 并退避 1s；退避期间不可领取")
    void failureSchedulesRetryWithBackoff() {
        AiTask task = enqueue(USER, "k1");
        AiTask running = repository.claimNext("w1", NOW, 60).orElseThrow();

        assertThat(repository.markFailedOrRetried(
                running, "w1", "boom", 3, NOW)).isTrue();

        AiTask reloaded = reload(task.id());
        assertThat(reloaded.status()).isEqualTo(AiTaskStatus.QUEUED);
        assertThat(reloaded.retryCount()).isEqualTo(1);
        assertThat(reloaded.errorCode()).isEqualTo("boom");
        assertThat(reloaded.nextRetryAt()).isEqualTo(NOW.plusSeconds(1));
        assertThat(repository.claimNext("w1", NOW, 60)).isEmpty();
        assertThat(repository.claimNext("w1", NOW.plusSeconds(2), 60)).isPresent();
    }

    @Test
    @DisplayName("重试上限：第 4 次失败直接 failed，绝不出现第 4 次重试")
    void retryLimitIsThree() {
        AiTask task = enqueue(USER, "k1");
        Instant now = NOW;
        for (int attempt = 1; attempt <= 4; attempt++) {
            AiTask running = repository.claimNext("w1", now, 60).orElseThrow();
            assertThat(repository.markFailedOrRetried(
                    running, "w1", "boom", 3, now)).isTrue();
            AiTask reloaded = reload(task.id());
            if (attempt < 4) {
                assertThat(reloaded.status()).isEqualTo(AiTaskStatus.QUEUED);
                assertThat(reloaded.retryCount()).isEqualTo(attempt);
            } else {
                assertThat(reloaded.status()).isEqualTo(AiTaskStatus.FAILED);
                assertThat(reloaded.retryCount()).isEqualTo(3);
                assertThat(reloaded.finishedAt()).isEqualTo(now);
            }
            now = now.plusSeconds(120);
        }
        assertThat(repository.claimNext("w1", now.plusSeconds(600), 60)).isEmpty();
    }

    @Test
    @DisplayName("租约过期：回收为 queued 且消耗一次重试；上限后转 failed")
    void reclaimExpiredLease() {
        AiTask task = enqueue(USER, "k1");
        repository.claimNext("w1", NOW, 60).orElseThrow();

        assertThat(repository.reclaimExpired(NOW.plusSeconds(61), 3)).isEqualTo(1);

        AiTask reloaded = reload(task.id());
        assertThat(reloaded.status()).isEqualTo(AiTaskStatus.QUEUED);
        assertThat(reloaded.retryCount()).isEqualTo(1);
        assertThat(reloaded.errorCode()).isEqualTo("lease_expired");
        assertThat(reloaded.lockedBy()).isNull();
    }

    @Test
    @DisplayName("正常停机释放：回到 queued，不消耗重试预算")
    void releaseDoesNotConsumeRetryBudget() {
        AiTask task = enqueue(USER, "k1");
        repository.claimNext("w1", NOW, 60).orElseThrow();

        assertThat(repository.releaseByWorker("w1")).isEqualTo(1);

        AiTask reloaded = reload(task.id());
        assertThat(reloaded.status()).isEqualTo(AiTaskStatus.QUEUED);
        assertThat(reloaded.retryCount()).isZero();
        assertThat(reloaded.lockedBy()).isNull();
    }

    @Test
    @DisplayName("租户隔离：跨用户查询不可达")
    void tenantIsolation() {
        AiTask task = enqueue(USER, "k1");

        assertThat(repository.findByIdAndUserId(task.id(), OTHER)).isEmpty();
        assertThat(repository.listByUserId(OTHER, 20)).isEmpty();
        assertThat(repository.listByUserId(USER, 20)).hasSize(1);
    }

    private AiTask enqueue(long userId, String key) {
        return repository.enqueue(userId, AiTaskType.FACT_EXTRACTION, key, PAYLOAD);
    }

    private AiTask reload(long id) {
        return repository.findByIdAndUserId(id, USER).orElseThrow();
    }
}
