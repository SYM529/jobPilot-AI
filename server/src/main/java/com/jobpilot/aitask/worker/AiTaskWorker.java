package com.jobpilot.aitask.worker;

import java.time.Clock;
import java.time.Instant;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;

import com.jobpilot.aitask.config.AiTaskProperties;
import com.jobpilot.aitask.domain.AiTask;
import com.jobpilot.aitask.repository.AiTaskRepository;

import jakarta.annotation.PreDestroy;

/**
 * 异步任务 worker（单实例 MVP；{@code @Scheduled} 轮询 + {@code @Async} 执行）。
 *
 * <p>每一轮：
 * <ol>
 *   <li>回收租约过期的 running（崩溃/停机残留）→ queued 或 failed；</li>
 *   <li>原子领取一条 queued 且退避时间已到的任务；</li>
 *   <li>交给 {@link AiTaskExecutionService} 在独立线程池执行（不阻塞轮询）。</li>
 * </ol>
 *
 * <p>正常停机时 {@link #releaseOwned()} 把本 worker 持有的 running 归还队列，
 * <b>不消耗</b>失败重试预算。
 */
public class AiTaskWorker {

    private static final Logger log = LoggerFactory.getLogger(AiTaskWorker.class);

    private final AiTaskRepository repository;

    private final AiTaskExecutionService executionService;

    private final AiTaskProperties properties;

    private final Clock clock;

    /** 实例 + 启动 UUID：重启必须不同，避免旧进程身份被复用。 */
    private final String workerId = "ai-task-" + UUID.randomUUID();

    private final AtomicBoolean polling = new AtomicBoolean(false);

    public AiTaskWorker(
            AiTaskRepository repository,
            AiTaskExecutionService executionService,
            AiTaskProperties properties,
            Clock clock) {
        this.repository = Objects.requireNonNull(repository, "repository 不能为 null");
        this.executionService = Objects.requireNonNull(
                executionService, "executionService 不能为 null");
        this.properties = Objects.requireNonNull(properties, "properties 不能为 null");
        this.clock = Objects.requireNonNull(clock, "clock 不能为 null");
    }

    @Scheduled(fixedDelayString = "${app.ai-tasks.poll-interval-ms:2000}")
    public void poll() {
        if (!polling.compareAndSet(false, true)) {
            return;
        }
        try {
            pollOnce();
        } catch (RuntimeException ex) {
            log.warn("ai task poll failed: reason={}", ex.getClass().getSimpleName());
        } finally {
            polling.set(false);
        }
    }

    /**
     * 执行一轮（测试可直接调用，不依赖调度器）。
     *
     * @return 本轮回收 + 领取的任务数
     */
    public int pollOnce() {
        Instant now = clock.instant();
        int reclaimed = repository.reclaimExpired(now, properties.getMaxRetries());
        if (reclaimed > 0) {
            log.info("ai tasks reclaimed: count={} reason=lease_expired", reclaimed);
        }
        Optional<AiTask> claimed = repository.claimNext(
                workerId, now, properties.getLeaseSeconds());
        claimed.ifPresent(executionService::execute);
        return reclaimed + (claimed.isPresent() ? 1 : 0);
    }

    /** 正常停机：归还本 worker 持有的任务，不消耗重试预算。 */
    @PreDestroy
    public void releaseOwned() {
        int released = repository.releaseByWorker(workerId);
        if (released > 0) {
            log.info("ai tasks released on shutdown: count={}", released);
        }
    }

    public String workerId() {
        return workerId;
    }
}
