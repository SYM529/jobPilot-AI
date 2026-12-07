package com.jobpilot.aitask.repository;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Objects;
import java.util.Optional;

import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.JdbcTemplate;

import com.jobpilot.aitask.domain.AiTask;
import com.jobpilot.aitask.domain.AiTaskStatus;
import com.jobpilot.aitask.domain.AiTaskType;

/**
 * {@code ai_tasks}（V21）的 JDBC 适配器。
 *
 * <p>条件 UPDATE 是唯一的并发控制手段（不依赖 JVM 锁）：
 * <ul>
 *   <li>领取：{@code status='queued' AND (next_retry_at IS NULL OR next_retry_at<=?)}
 *       → {@code running + locked_by + lease_until + lease_generation+1}；</li>
 *   <li>完成/失败：必须同时匹配 {@code status='running' + locked_by + lease_generation
 *       + lease_until>now}（fencing），旧 worker 的迟到写入返回 0；</li>
 *   <li>失败重试两条 UPDATE 以 {@code retry_count >= / < maxRetries} 互斥，
 *       结构上不可能出现第 4 次失败重试。</li>
 * </ul>
 *
 * <p>所有用户侧查询都带 {@code user_id}；worker 侧更新带所有权条件。
 */
public class JdbcAiTaskRepository implements AiTaskRepository {

    public static final String COLUMNS =
            "id, user_id, task_type, status, idempotency_key, payload_json, result_json, "
                    + "retry_count, error_code, started_at, finished_at, locked_by, lease_until, "
                    + "lease_generation, next_retry_at, created_at";

    private static final String INSERT_SQL =
            "INSERT INTO ai_tasks (user_id, task_type, status, idempotency_key, payload_json, "
                    + "retry_count, lease_generation, created_at) "
                    + "VALUES (?, ?, 'queued', ?, ?, 0, 0, ?)";

    private static final String FIND_BY_ID_SQL =
            "SELECT " + COLUMNS + " FROM ai_tasks WHERE id = ?";

    private static final String FIND_BY_ID_AND_USER_SQL =
            "SELECT " + COLUMNS + " FROM ai_tasks WHERE id = ? AND user_id = ?";

    private static final String FIND_BY_KEY_SQL =
            "SELECT " + COLUMNS + " FROM ai_tasks WHERE user_id = ? AND idempotency_key = ?";

    private static final String LIST_BY_USER_SQL =
            "SELECT " + COLUMNS + " FROM ai_tasks WHERE user_id = ? ORDER BY id DESC LIMIT ?";

    private static final String LIST_BY_USER_AND_TYPE_SQL =
            "SELECT " + COLUMNS + " FROM ai_tasks WHERE user_id = ? AND task_type = ? "
                    + "ORDER BY id DESC LIMIT ?";

    private static final String FIND_CLAIMABLE_ID_SQL =
            "SELECT id FROM ai_tasks WHERE status = 'queued' "
                    + "AND (next_retry_at IS NULL OR next_retry_at <= ?) ORDER BY id LIMIT 1";

    private static final String CLAIM_SQL =
            "UPDATE ai_tasks SET status = 'running', locked_by = ?, lease_until = ?, "
                    + "lease_generation = lease_generation + 1, "
                    + "started_at = COALESCE(started_at, ?), next_retry_at = NULL "
                    + "WHERE id = ? AND status = 'queued' "
                    + "AND (next_retry_at IS NULL OR next_retry_at <= ?)";

    private static final String COMPLETE_SQL =
            "UPDATE ai_tasks SET status = 'completed', result_json = ?, finished_at = ?, "
                    + "locked_by = NULL, lease_until = NULL, error_code = NULL "
                    + "WHERE id = ? AND status = 'running' AND locked_by = ? "
                    + "AND lease_generation = ? AND lease_until IS NOT NULL AND lease_until > ?";

    private static final String FAIL_TERMINAL_SQL =
            "UPDATE ai_tasks SET status = 'failed', error_code = ?, finished_at = ?, "
                    + "locked_by = NULL, lease_until = NULL "
                    + "WHERE id = ? AND status = 'running' AND locked_by = ? "
                    + "AND lease_generation = ? AND lease_until IS NOT NULL AND lease_until > ? "
                    + "AND retry_count >= ?";

    private static final String FAIL_RETRY_SQL =
            "UPDATE ai_tasks SET status = 'queued', retry_count = retry_count + 1, "
                    + "next_retry_at = ?, error_code = ?, locked_by = NULL, lease_until = NULL "
                    + "WHERE id = ? AND status = 'running' AND locked_by = ? "
                    + "AND lease_generation = ? AND lease_until IS NOT NULL AND lease_until > ? "
                    + "AND retry_count < ?";

    private static final String FIND_EXPIRED_SQL =
            "SELECT id, retry_count FROM ai_tasks WHERE status = 'running' "
                    + "AND lease_until IS NOT NULL AND lease_until <= ?";

    private static final String RECLAIM_TERMINAL_SQL =
            "UPDATE ai_tasks SET status = 'failed', error_code = 'lease_expired', "
                    + "finished_at = ?, locked_by = NULL, lease_until = NULL "
                    + "WHERE id = ? AND status = 'running' AND lease_until IS NOT NULL "
                    + "AND lease_until <= ? AND retry_count >= ?";

    private static final String RECLAIM_RETRY_SQL =
            "UPDATE ai_tasks SET status = 'queued', retry_count = retry_count + 1, "
                    + "next_retry_at = ?, error_code = 'lease_expired', "
                    + "locked_by = NULL, lease_until = NULL "
                    + "WHERE id = ? AND status = 'running' AND lease_until IS NOT NULL "
                    + "AND lease_until <= ? AND retry_count < ?";

    private static final String RELEASE_SQL =
            "UPDATE ai_tasks SET status = 'queued', locked_by = NULL, lease_until = NULL "
                    + "WHERE status = 'running' AND locked_by = ?";

    private final JdbcTemplate jdbcTemplate;

    private final Clock clock;

    public JdbcAiTaskRepository(JdbcTemplate jdbcTemplate, Clock clock) {
        this.jdbcTemplate = Objects.requireNonNull(jdbcTemplate, "jdbcTemplate 不能为 null");
        this.clock = Objects.requireNonNull(clock, "clock 不能为 null");
    }

    @Override
    public AiTask enqueue(
            long userId, AiTaskType taskType, String idempotencyKey, String payloadJson) {
        if (userId <= 0) {
            throw new IllegalArgumentException("userId 必须为正整数");
        }
        Objects.requireNonNull(taskType, "taskType 不能为 null");
        Optional<AiTask> existing = findByKey(userId, idempotencyKey);
        if (existing.isPresent()) {
            return existing.get();
        }
        try {
            jdbcTemplate.update(INSERT_SQL, userId, taskType.dbValue(), idempotencyKey,
                    payloadJson, Timestamp.from(clock.instant()));
        } catch (DuplicateKeyException ignored) {
            // 并发重复提交：唯一键兜底，回读既有任务
        }
        return findByKey(userId, idempotencyKey)
                .orElseThrow(() -> new IllegalStateException("异步任务写入后无法回读"));
    }

    @Override
    public Optional<AiTask> findByIdAndUserId(long id, long userId) {
        return jdbcTemplate.query(FIND_BY_ID_AND_USER_SQL, this::map, id, userId)
                .stream().findFirst();
    }

    @Override
    public List<AiTask> listByUserId(long userId, int limit) {
        int safeLimit = Math.max(1, Math.min(limit, 100));
        return jdbcTemplate.query(LIST_BY_USER_SQL, this::map, userId, safeLimit);
    }

    @Override
    public List<AiTask> listByUserIdAndType(long userId, AiTaskType taskType, int limit) {
        Objects.requireNonNull(taskType, "taskType 不能为 null");
        int safeLimit = Math.max(1, Math.min(limit, MAX_TYPE_LIST_LIMIT));
        return jdbcTemplate.query(
                LIST_BY_USER_AND_TYPE_SQL, this::map, userId, taskType.dbValue(), safeLimit);
    }

    @Override
    public Optional<AiTask> claimNext(String workerId, Instant now, int leaseSeconds) {
        List<Long> ids = jdbcTemplate.queryForList(
                FIND_CLAIMABLE_ID_SQL, Long.class, Timestamp.from(now));
        if (ids.isEmpty()) {
            return Optional.empty();
        }
        long id = ids.get(0);
        int updated = jdbcTemplate.update(CLAIM_SQL,
                workerId,
                Timestamp.from(now.plusSeconds(leaseSeconds)),
                Timestamp.from(now),
                id,
                Timestamp.from(now));
        if (updated == 0) {
            return Optional.empty();
        }
        return findById(id);
    }

    @Override
    public boolean markCompleted(
            long id, String workerId, long leaseGeneration, String resultJson, Instant now) {
        return jdbcTemplate.update(COMPLETE_SQL, resultJson, Timestamp.from(now),
                id, workerId, leaseGeneration, Timestamp.from(now)) == 1;
    }

    @Override
    public boolean markFailedOrRetried(
            AiTask task, String workerId, String errorCode, int maxRetries, Instant now) {
        if (task.retryCount() >= maxRetries) {
            return jdbcTemplate.update(FAIL_TERMINAL_SQL, errorCode, Timestamp.from(now),
                    task.id(), workerId, task.leaseGeneration(), Timestamp.from(now),
                    maxRetries) == 1;
        }
        Instant nextRetryAt = now.plus(Duration.ofSeconds(
                AiTaskRepository.backoffSeconds(task.retryCount() + 1)));
        return jdbcTemplate.update(FAIL_RETRY_SQL, Timestamp.from(nextRetryAt), errorCode,
                task.id(), workerId, task.leaseGeneration(), Timestamp.from(now),
                maxRetries) == 1;
    }

    @Override
    public int reclaimExpired(Instant now, int maxRetries) {
        List<ExpiredRow> expired = jdbcTemplate.query(FIND_EXPIRED_SQL,
                (rs, rowNum) -> new ExpiredRow(
                        rs.getLong("id"), rs.getInt("retry_count")),
                Timestamp.from(now));
        int reclaimed = 0;
        for (ExpiredRow row : expired) {
            int updated;
            if (row.retryCount() >= maxRetries) {
                updated = jdbcTemplate.update(RECLAIM_TERMINAL_SQL, Timestamp.from(now),
                        row.id(), Timestamp.from(now), maxRetries);
            } else {
                Instant nextRetryAt = now.plus(Duration.ofSeconds(
                        AiTaskRepository.backoffSeconds(row.retryCount() + 1)));
                updated = jdbcTemplate.update(RECLAIM_RETRY_SQL, Timestamp.from(nextRetryAt),
                        row.id(), Timestamp.from(now), maxRetries);
            }
            reclaimed += updated;
        }
        return reclaimed;
    }

    @Override
    public int releaseByWorker(String workerId) {
        return jdbcTemplate.update(RELEASE_SQL, workerId);
    }

    private Optional<AiTask> findByKey(long userId, String idempotencyKey) {
        return jdbcTemplate.query(FIND_BY_KEY_SQL, this::map, userId, idempotencyKey)
                .stream().findFirst();
    }

    private Optional<AiTask> findById(long id) {
        return jdbcTemplate.query(FIND_BY_ID_SQL, this::map, id).stream().findFirst();
    }

    private AiTask map(ResultSet rs, int rowNum) throws SQLException {
        return new AiTask(
                rs.getLong("id"),
                rs.getLong("user_id"),
                AiTaskType.fromDbValue(rs.getString("task_type")),
                AiTaskStatus.fromDbValue(rs.getString("status")),
                rs.getString("idempotency_key"),
                rs.getString("payload_json"),
                rs.getString("result_json"),
                rs.getInt("retry_count"),
                rs.getString("error_code"),
                instant(rs, "started_at"),
                instant(rs, "finished_at"),
                rs.getString("locked_by"),
                instant(rs, "lease_until"),
                rs.getLong("lease_generation"),
                instant(rs, "next_retry_at"),
                instant(rs, "created_at"));
    }

    private static Instant instant(ResultSet rs, String column) throws SQLException {
        Timestamp value = rs.getTimestamp(column);
        return value == null ? null : value.toInstant();
    }

    /** 租约过期待回收行（id 用 long，避免大 id 截断）。 */
    private record ExpiredRow(long id, int retryCount) {
    }
}
