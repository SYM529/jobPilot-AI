package com.jobpilot.aitask.repository;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;

import com.jobpilot.aitask.domain.AiTask;
import com.jobpilot.aitask.domain.AiTaskStatus;
import com.jobpilot.aitask.domain.AiTaskType;

/**
 * {@link AiTaskRepository} 的进程内存实现（{@code app.persistence.mode=memory}，默认）。
 *
 * <p><b>明确声明</b>：本实现不提供数据库级别的原子性/跨进程互斥，仅以
 * {@code synchronized} 模拟单实例下的条件更新语义；重启后任务丢失。
 * 它是本地开发/测试的默认实现；多实例与持久化需切到 JDBC 实现。
 */
public class InMemoryAiTaskRepository implements AiTaskRepository {

    private final Clock clock;

    private final Map<Long, Row> rows = new LinkedHashMap<>();

    private final Map<String, Long> idempotencyIndex = new LinkedHashMap<>();

    private long sequence = 0;

    public InMemoryAiTaskRepository(Clock clock) {
        this.clock = Objects.requireNonNull(clock, "clock 不能为 null");
    }

    @Override
    public synchronized AiTask enqueue(
            long userId, AiTaskType taskType, String idempotencyKey, String payloadJson) {
        requirePositive(userId, "userId");
        Objects.requireNonNull(taskType, "taskType 不能为 null");
        requireKey(idempotencyKey);
        String indexKey = indexKey(userId, idempotencyKey);
        Long existing = idempotencyIndex.get(indexKey);
        if (existing != null) {
            return rows.get(existing).toDomain();
        }
        Instant now = clock.instant();
        Row row = new Row();
        row.id = ++sequence;
        row.userId = userId;
        row.taskType = taskType;
        row.status = AiTaskStatus.QUEUED;
        row.idempotencyKey = idempotencyKey;
        row.payloadJson = payloadJson;
        row.retryCount = 0;
        row.leaseGeneration = 0;
        row.createdAt = now;
        rows.put(row.id, row);
        idempotencyIndex.put(indexKey, row.id);
        return row.toDomain();
    }

    @Override
    public synchronized Optional<AiTask> findByIdAndUserId(long id, long userId) {
        Row row = rows.get(id);
        if (row == null || row.userId != userId) {
            return Optional.empty();
        }
        return Optional.of(row.toDomain());
    }

    @Override
    public synchronized List<AiTask> listByUserId(long userId, int limit) {
        int safeLimit = Math.max(1, Math.min(limit, 100));
        List<AiTask> result = new ArrayList<>();
        List<Row> ordered = new ArrayList<>(rows.values());
        ordered.sort((left, right) -> Long.compare(right.id, left.id));
        for (Row row : ordered) {
            if (row.userId == userId && result.size() < safeLimit) {
                result.add(row.toDomain());
            }
        }
        return List.copyOf(result);
    }

    @Override
    public synchronized List<AiTask> listByUserIdAndType(
            long userId, AiTaskType taskType, int limit) {
        Objects.requireNonNull(taskType, "taskType 不能为 null");
        int safeLimit = Math.max(1, Math.min(limit, MAX_TYPE_LIST_LIMIT));
        List<AiTask> result = new ArrayList<>();
        List<Row> ordered = new ArrayList<>(rows.values());
        ordered.sort((left, right) -> Long.compare(right.id, left.id));
        for (Row row : ordered) {
            if (row.userId == userId && row.taskType == taskType
                    && result.size() < safeLimit) {
                result.add(row.toDomain());
            }
        }
        return List.copyOf(result);
    }

    @Override
    public synchronized Optional<AiTask> claimNext(
            String workerId, Instant now, int leaseSeconds) {
        requireKey(workerId);
        Objects.requireNonNull(now, "now 不能为 null");
        if (leaseSeconds <= 0) {
            throw new IllegalArgumentException("leaseSeconds 必须为正");
        }
        for (Row row : rows.values()) {
            if (row.status != AiTaskStatus.QUEUED) {
                continue;
            }
            if (row.nextRetryAt != null && row.nextRetryAt.isAfter(now)) {
                continue;
            }
            row.status = AiTaskStatus.RUNNING;
            row.lockedBy = workerId;
            row.leaseUntil = now.plusSeconds(leaseSeconds);
            row.leaseGeneration = row.leaseGeneration + 1;
            row.startedAt = row.startedAt == null ? now : row.startedAt;
            row.nextRetryAt = null;
            return Optional.of(row.toDomain());
        }
        return Optional.empty();
    }

    @Override
    public synchronized boolean markCompleted(
            long id, String workerId, long leaseGeneration, String resultJson, Instant now) {
        Row row = owned(id, workerId, leaseGeneration);
        if (row == null) {
            return false;
        }
        row.status = AiTaskStatus.COMPLETED;
        row.resultJson = resultJson;
        row.finishedAt = now;
        row.lockedBy = null;
        row.leaseUntil = null;
        row.errorCode = null;
        return true;
    }

    @Override
    public synchronized boolean markFailedOrRetried(
            AiTask task, String workerId, String errorCode, int maxRetries, Instant now) {
        Row row = owned(task.id(), workerId, task.leaseGeneration());
        if (row == null) {
            return false;
        }
        row.errorCode = errorCode;
        row.lockedBy = null;
        row.leaseUntil = null;
        if (row.retryCount >= maxRetries) {
            row.status = AiTaskStatus.FAILED;
            row.finishedAt = now;
            row.nextRetryAt = null;
            return true;
        }
        row.retryCount = row.retryCount + 1;
        row.status = AiTaskStatus.QUEUED;
        row.nextRetryAt = now.plus(Duration.ofSeconds(
                AiTaskRepository.backoffSeconds(row.retryCount)));
        return true;
    }

    @Override
    public synchronized int reclaimExpired(Instant now, int maxRetries) {
        int reclaimed = 0;
        for (Row row : rows.values()) {
            if (row.status != AiTaskStatus.RUNNING || row.leaseUntil == null
                    || row.leaseUntil.isAfter(now)) {
                continue;
            }
            row.errorCode = "lease_expired";
            row.lockedBy = null;
            row.leaseUntil = null;
            if (row.retryCount >= maxRetries) {
                row.status = AiTaskStatus.FAILED;
                row.finishedAt = now;
                row.nextRetryAt = null;
            } else {
                row.retryCount = row.retryCount + 1;
                row.status = AiTaskStatus.QUEUED;
                row.nextRetryAt = now.plus(Duration.ofSeconds(
                        AiTaskRepository.backoffSeconds(row.retryCount)));
            }
            reclaimed++;
        }
        return reclaimed;
    }

    @Override
    public synchronized int releaseByWorker(String workerId) {
        int released = 0;
        for (Row row : rows.values()) {
            if (row.status == AiTaskStatus.RUNNING && workerId.equals(row.lockedBy)) {
                row.status = AiTaskStatus.QUEUED;
                row.lockedBy = null;
                row.leaseUntil = null;
                released++;
            }
        }
        return released;
    }

    /** 测试支持：清空全部任务（等价于进程重启后的内存状态）。 */
    public synchronized void clear() {
        rows.clear();
        idempotencyIndex.clear();
        sequence = 0;
    }

    private Row owned(long id, String workerId, long leaseGeneration) {
        Row row = rows.get(id);
        if (row == null || row.status != AiTaskStatus.RUNNING
                || !Objects.equals(row.lockedBy, workerId)
                || row.leaseGeneration != leaseGeneration) {
            return null;
        }
        return row;
    }

    private static String indexKey(long userId, String idempotencyKey) {
        return userId + "\u0000" + idempotencyKey;
    }

    private static void requirePositive(long value, String field) {
        if (value <= 0) {
            throw new IllegalArgumentException(field + " 必须为正整数");
        }
    }

    private static void requireKey(String value) {
        if (value == null || value.isBlank() || value.length() > 128) {
            throw new IllegalArgumentException("标识必须为 1..128 个字符");
        }
    }

    /** 可变行（仅在本类内部使用；对外始终返回不可变 {@link AiTask}）。 */
    private static final class Row {
        long id;
        long userId;
        AiTaskType taskType;
        AiTaskStatus status;
        String idempotencyKey;
        String payloadJson;
        String resultJson;
        int retryCount;
        String errorCode;
        Instant startedAt;
        Instant finishedAt;
        String lockedBy;
        Instant leaseUntil;
        long leaseGeneration;
        Instant nextRetryAt;
        Instant createdAt;

        AiTask toDomain() {
            return new AiTask(id, userId, taskType, status, idempotencyKey, payloadJson,
                    resultJson, retryCount, errorCode, startedAt, finishedAt, lockedBy,
                    leaseUntil, leaseGeneration, nextRetryAt, createdAt);
        }
    }
}
