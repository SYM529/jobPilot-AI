package com.jobpilot.aitask.service;

import java.time.Instant;
import java.util.List;
import java.util.Objects;

import com.jobpilot.aitask.domain.AiTask;
import com.jobpilot.aitask.domain.AiTaskType;
import com.jobpilot.aitask.repository.AiTaskRepository;
import com.jobpilot.common.api.ApiErrorCode;
import com.jobpilot.common.exception.BusinessException;

/**
 * 异步任务应用服务（MVP #13）。
 *
 * <p>当前唯一任务类型是简历事实抽取：入队只保存资源标识，执行仍复用
 * {@code ResumeFactExtractionService}（准入裁决与抽取逻辑不变）。
 * 查询全部按认证上下文 userId 隔离，跨用户统一 {@code 40413}。
 */
public class AiTaskService {

    private final AiTaskRepository repository;

    public AiTaskService(AiTaskRepository repository) {
        this.repository = Objects.requireNonNull(repository, "repository 不能为 null");
    }

    /**
     * 入队一次简历事实抽取（旧入口：按用户 + 简历版本幂等）。
     *
     * @deprecated 新调用方应使用带 {@code idempotencyKey} 的重载：一次用户动作一个键，
     *             重新抽取才能产生新任务。本重载保留给既有测试/内部调用。
     */
    @Deprecated
    public TaskView enqueueFactExtraction(long userId, long resumeId, long resumeVersionId) {
        return enqueueFactExtraction(userId, resumeId, resumeVersionId, null);
    }

    /**
     * 入队一次简历事实抽取。
     *
     * <p><b>幂等语义</b>：幂等键 = {@code fact_extraction:<versionId>[:<clientKey>]}。
     * 客户端一次用户动作生成一个键；同一次请求的网络重试复用同一个键（不会重复执行），
     * 用户主动“重新抽取”则生成新键（产生新任务）。未提供键时退化为按版本幂等（兼容旧调用）。
     *
     * <p>版本归属与可访问性由执行阶段复用既有抽取服务裁决；入队本身不写业务数据。
     */
    public TaskView enqueueFactExtraction(
            long userId, long resumeId, long resumeVersionId, String idempotencyKey) {
        if (resumeId <= 0 || resumeVersionId <= 0) {
            throw new BusinessException(ApiErrorCode.INVALID_ARGUMENT,
                    "resumeId / resumeVersionId 必须为正整数");
        }
        String payload = "{\"resumeId\":" + resumeId
                + ",\"resumeVersionId\":" + resumeVersionId + "}";
        String clientKey = normalizeIdempotencyKey(idempotencyKey);
        String keyBase = AiTaskType.FACT_EXTRACTION.dbValue() + ":" + resumeVersionId;
        String fullKey = clientKey == null ? keyBase : keyBase + ":" + clientKey;
        return TaskView.from(repository.enqueue(
                userId, AiTaskType.FACT_EXTRACTION, fullKey, payload));
    }

    private static String normalizeIdempotencyKey(String idempotencyKey) {
        if (idempotencyKey == null || idempotencyKey.isBlank()) {
            return null;
        }
        String trimmed = idempotencyKey.strip();
        if (trimmed.length() > 64 || !trimmed.matches("[A-Za-z0-9_-]+")) {
            throw new BusinessException(ApiErrorCode.INVALID_ARGUMENT,
                    "Idempotency-Key 必须为 1..64 位字母、数字、下划线或短横线");
        }
        return trimmed;
    }

    public TaskView get(long userId, long taskId) {
        return repository.findByIdAndUserId(taskId, userId)
                .map(TaskView::from)
                .orElseThrow(() -> new BusinessException(ApiErrorCode.AI_TASK_NOT_FOUND, null));
    }

    public List<TaskView> list(long userId, int limit) {
        int safeLimit = Math.max(1, Math.min(limit, 100));
        return repository.listByUserId(userId, safeLimit).stream()
                .map(TaskView::from)
                .toList();
    }

    /** 任务视图（不包含 payload 中的任何个人文本；result 为处理器写入的 JSON）。 */
    public record TaskView(
            long taskId,
            String taskType,
            String status,
            int retryCount,
            int maxRetries,
            String errorCode,
            String resultJson,
            Instant createdAt,
            Instant startedAt,
            Instant finishedAt,
            Instant nextRetryAt) {

        static TaskView from(AiTask task) {
            return new TaskView(
                    task.id(),
                    task.taskType().dbValue(),
                    task.status().dbValue(),
                    task.retryCount(),
                    AiTask.MAX_FAILED_RETRIES,
                    task.errorCode(),
                    task.resultJson(),
                    task.createdAt(),
                    task.startedAt(),
                    task.finishedAt(),
                    task.nextRetryAt());
        }
    }
}
