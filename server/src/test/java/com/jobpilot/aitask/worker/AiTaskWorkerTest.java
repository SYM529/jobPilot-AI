package com.jobpilot.aitask.worker;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.List;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import com.jobpilot.aitask.config.AiTaskProperties;
import com.jobpilot.aitask.domain.AiTask;
import com.jobpilot.aitask.domain.AiTaskStatus;
import com.jobpilot.aitask.domain.AiTaskType;
import com.jobpilot.aitask.handler.AiTaskFailureException;
import com.jobpilot.aitask.handler.AiTaskHandler;
import com.jobpilot.aitask.repository.InMemoryAiTaskRepository;
import com.jobpilot.aitask.service.AiTaskService;

/**
 * 异步 worker 测试（MVP #13）：同步驱动 {@link AiTaskWorker#pollOnce()}，
 * 覆盖成功完成、失败重试、重试上限与正常停机释放。
 */
class AiTaskWorkerTest {

    private static final long USER = 7L;

    private static final Instant NOW = Instant.parse("2026-12-06T10:00:00Z");

    private MutableClock clock;

    private InMemoryAiTaskRepository repository;

    private StubHandler handler;

    private AiTaskWorker worker;

    private AiTaskService service;

    @BeforeEach
    void setUp() {
        clock = new MutableClock(NOW);
        repository = new InMemoryAiTaskRepository(clock);
        handler = new StubHandler();
        AiTaskProperties properties = new AiTaskProperties();
        AiTaskExecutionService executionService = new AiTaskExecutionService(
                repository, List.of(handler), clock, properties.getMaxRetries());
        worker = new AiTaskWorker(repository, executionService, properties, clock);
        service = new AiTaskService(repository);
    }

    @Test
    @DisplayName("成功：领取后执行处理器并写 completed + result_json")
    void successCompletesTask() {
        AiTaskService.TaskView enqueued = service.enqueueFactExtraction(USER, 1, 2);

        int processed = worker.pollOnce();

        assertThat(processed).isEqualTo(1);
        AiTask task = reload(enqueued.taskId());
        assertThat(task.status()).isEqualTo(AiTaskStatus.COMPLETED);
        assertThat(task.resultJson()).isEqualTo("{\"ok\":true}");
        assertThat(handler.calls).isEqualTo(1);
    }

    @Test
    @DisplayName("失败：退避重排；4 次失败后终态 failed，不再领取")
    void failuresRetryThenFail() {
        handler.fail = true;
        AiTaskService.TaskView enqueued = service.enqueueFactExtraction(USER, 1, 2);

        for (int attempt = 1; attempt <= 4; attempt++) {
            worker.pollOnce();
            AiTask task = reload(enqueued.taskId());
            if (attempt < 4) {
                assertThat(task.status()).isEqualTo(AiTaskStatus.QUEUED);
                assertThat(task.retryCount()).isEqualTo(attempt);
            } else {
                assertThat(task.status()).isEqualTo(AiTaskStatus.FAILED);
                assertThat(task.retryCount()).isEqualTo(3);
            }
            clock.advance(Duration.ofSeconds(30));
        }
        assertThat(worker.pollOnce()).isZero();
        assertThat(handler.calls).isEqualTo(4);
    }

    @Test
    @DisplayName("业务失败：error_code 保留真实原因，不落异常类名")
    void businessFailureKeepsErrorCode() {
        handler.failure = new AiTaskFailureException("ai_unavailable");
        AiTaskService.TaskView enqueued = service.enqueueFactExtraction(USER, 1, 2);

        worker.pollOnce();
        AiTask requeued = reload(enqueued.taskId());
        assertThat(requeued.status()).isEqualTo(AiTaskStatus.QUEUED);
        assertThat(requeued.errorCode()).isEqualTo("ai_unavailable");

        for (int attempt = 0; attempt < 3; attempt++) {
            clock.advance(Duration.ofSeconds(30));
            worker.pollOnce();
        }
        AiTask failed = reload(enqueued.taskId());
        assertThat(failed.status()).isEqualTo(AiTaskStatus.FAILED);
        assertThat(failed.errorCode()).isEqualTo("ai_unavailable");
    }

    @Test
    @DisplayName("不可重试的业务失败：一次即终态，不消耗重试次数")
    void nonRetryableFailureFailsImmediately() {
        handler.failure = new AiTaskFailureException("not_configured", false);
        AiTaskService.TaskView enqueued = service.enqueueFactExtraction(USER, 1, 2);

        worker.pollOnce();

        AiTask failed = reload(enqueued.taskId());
        assertThat(failed.status()).isEqualTo(AiTaskStatus.FAILED);
        assertThat(failed.retryCount()).isZero();
        assertThat(failed.errorCode()).isEqualTo("not_configured");
        assertThat(handler.calls).isEqualTo(1);
    }

    @Test
    @DisplayName("正常停机：worker 释放自己持有的 running，retry_count 不变")
    void releaseOnShutdown() {
        AiTaskService.TaskView enqueued = service.enqueueFactExtraction(USER, 1, 2);
        repository.claimNext(worker.workerId(), NOW, 60).orElseThrow();

        worker.releaseOwned();

        AiTask task = reload(enqueued.taskId());
        assertThat(task.status()).isEqualTo(AiTaskStatus.QUEUED);
        assertThat(task.retryCount()).isZero();
        assertThat(task.lockedBy()).isNull();
    }

    private AiTask reload(long id) {
        return repository.findByIdAndUserId(id, USER).orElseThrow();
    }

    /** 可编程处理器：默认成功；{@code failure} 非空时抛该异常。 */
    private static final class StubHandler implements AiTaskHandler {

        boolean fail;

        RuntimeException failure;

        int calls;

        @Override
        public AiTaskType type() {
            return AiTaskType.FACT_EXTRACTION;
        }

        @Override
        public String execute(AiTask task) {
            calls++;
            if (failure != null) {
                throw failure;
            }
            if (fail) {
                throw new IllegalStateException("boom");
            }
            return "{\"ok\":true}";
        }
    }

    /** 可推进的 Clock（测试重试退避）。 */
    private static final class MutableClock extends Clock {

        private Instant instant;

        private MutableClock(Instant instant) {
            this.instant = instant;
        }

        void advance(Duration duration) {
            instant = instant.plus(duration);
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
