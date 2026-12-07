package com.jobpilot.aitask.worker;

import java.time.Clock;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Async;

import com.jobpilot.aitask.domain.AiTask;
import com.jobpilot.aitask.domain.AiTaskType;
import com.jobpilot.aitask.handler.AiTaskFailureException;
import com.jobpilot.aitask.handler.AiTaskHandler;
import com.jobpilot.aitask.repository.AiTaskRepository;
import com.jobpilot.common.exception.BusinessException;

/**
 * 异步任务执行器（{@code @Async} 线程池）。
 *
 * <p>职责边界：
 * <ul>
 *   <li>只通过任务行的 userId 驱动业务，不读取 SecurityContext（新线程没有它，且会串号）；</li>
 *   <li>成功 → {@code completed + result_json}；异常 → 按 0..3 重试预算转 queued 或 failed；
 *       业务性不可恢复失败（{@link AiTaskFailureException#retryable()} = false）直接终态，
 *       不消耗重试次数；</li>
 *   <li>所有状态写回都带 {@code locked_by + lease_generation}（fencing），
 *       租约已易主的迟到 worker 写入会被仓储拒绝；</li>
 *   <li>日志只记录任务 id / 类型 / 错误码，不记录 payload / result 原文。</li>
 * </ul>
 */
public class AiTaskExecutionService {

    private static final Logger log = LoggerFactory.getLogger(AiTaskExecutionService.class);

    private final AiTaskRepository repository;

    private final Map<AiTaskType, AiTaskHandler> handlers;

    private final Clock clock;

    private final int maxRetries;

    public AiTaskExecutionService(
            AiTaskRepository repository, List<AiTaskHandler> handlers,
            Clock clock, int maxRetries) {
        this.repository = Objects.requireNonNull(repository, "repository 不能为 null");
        this.clock = Objects.requireNonNull(clock, "clock 不能为 null");
        this.maxRetries = maxRetries;
        Map<AiTaskType, AiTaskHandler> byType = new EnumMap<>(AiTaskType.class);
        for (AiTaskHandler handler : handlers) {
            AiTaskHandler previous = byType.put(handler.type(), handler);
            if (previous != null) {
                throw new IllegalStateException(
                        "同一任务类型注册了多个处理器：" + handler.type().dbValue());
            }
        }
        this.handlers = Map.copyOf(byType);
    }

    /** 在 {@code aiTaskExecutor} 线程池中执行一条已领取的任务。 */
    @Async("aiTaskExecutor")
    public void execute(AiTask task) {
        Objects.requireNonNull(task, "task 不能为 null");
        AiTaskHandler handler = handlers.get(task.taskType());
        if (handler == null) {
            markFailed(task, "handler_not_found");
            return;
        }
        try {
            String resultJson = handler.execute(task);
            boolean written = repository.markCompleted(
                    task.id(), task.lockedBy(), task.leaseGeneration(),
                    resultJson, clock.instant());
            if (!written) {
                log.warn("ai task completion rejected (lease lost): taskId={} type={}",
                        task.id(), task.taskType().dbValue());
            }
        } catch (Exception ex) {
            String errorCode = classify(ex);
            // 确定性业务失败（配置缺失/输入非法）重试不会成功：直接终态，不消耗重试预算。
            int retryBudget = ex instanceof AiTaskFailureException failure && !failure.retryable()
                    ? 0 : maxRetries;
            boolean written = repository.markFailedOrRetried(
                    task, task.lockedBy(), errorCode, retryBudget, clock.instant());
            log.warn("ai task failed: taskId={} type={} error={} recorded={}",
                    task.id(), task.taskType().dbValue(), errorCode, written);
        }
    }

    private void markFailed(AiTask task, String errorCode) {
        boolean written = repository.markFailedOrRetried(
                task, task.lockedBy(), errorCode, maxRetries, clock.instant());
        log.warn("ai task failed: taskId={} type={} error={} recorded={}",
                task.id(), task.taskType().dbValue(), errorCode, written);
    }

    private static String classify(Exception ex) {
        // 业务失败优先：保留 not_configured / ai_unavailable 等真实原因，
        // 不要退化成异常类名。
        if (ex instanceof AiTaskFailureException failure) {
            return failure.errorCode();
        }
        if (ex instanceof BusinessException business && business.errorCode() != null) {
            return business.errorCode().name();
        }
        String simple = ex.getClass().getSimpleName();
        if (simple == null || simple.isBlank()) {
            simple = "UNEXPECTED_ERROR";
        }
        return simple.length() <= 64 ? simple : simple.substring(0, 64);
    }
}
