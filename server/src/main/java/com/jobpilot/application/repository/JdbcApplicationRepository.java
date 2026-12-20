package com.jobpilot.application.repository;

import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.Objects;
import java.util.Optional;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.jdbc.support.KeyHolder;
import org.springframework.stereotype.Repository;

import com.jobpilot.application.domain.Application;
import com.jobpilot.application.domain.ApplicationEnums;
import com.jobpilot.application.domain.ApplicationStatus;
import com.jobpilot.common.exception.BusinessException;
import com.jobpilot.common.api.ApiErrorCode;

/**
 * {@link ApplicationRepository} 的 JDBC 生产实现（E.6-A）。
 *
 * <p>列与 V15 迁移一一对应；隔离靠每条 SQL 带 {@code user_id}。
 * UQ(user_id, job_id) 是并发重复申请的最终保障（服务层做前置检查）。
 */
@Repository
public class JdbcApplicationRepository implements ApplicationRepository {

    private static final String SELECT_COLUMNS =
            "id, user_id, job_id, resume_version_id, status, applied_at, source, "
                    + "completion_source, completion_note, failure_reason, notes, "
                    + "created_at, updated_at, deleted_at";

    /**
     * 申请父行排他锁（E.10-C / N-7）。
     *
     * <p>{@code WHERE} 同时带 {@code user_id} 与 {@code id}：与冻结索引
     * {@code uk_applications_user_row (user_id, id)}（V15）完全匹配，锁落在该唯一索引记录上；
     * 行不存在时不加任何锁（也不报错），归属校验由服务层先行完成。
     */
    public static final String LOCK_ROW_SQL =
            "SELECT id FROM applications WHERE user_id = ? AND id = ? FOR UPDATE";

    private final JdbcTemplate jdbc;

    private final RowMapper<Application> mapper = this::map;

    public JdbcApplicationRepository(JdbcTemplate jdbc) {
        this.jdbc = Objects.requireNonNull(jdbc, "jdbc 不能为 null");
    }

    /**
     * 取父行排他锁（{@code SELECT ... FOR UPDATE}）。
     *
     * <p>必须在事务内调用；事务结束（提交/回滚）时释放。用于把"读水位 → 判上限 → 插版本"
     * 串行化，与审批路径的 {@code lockApplicationForApproval} 使用同一行、同一顺序。
     */
    @Override
    public void lockByIdAndUserId(long userId, long applicationId) {
        jdbc.query(LOCK_ROW_SQL, rs -> { }, userId, applicationId);
    }

    @Override
    public Application insert(NewApplication application) {
        String sql = "INSERT INTO applications (user_id, job_id, resume_version_id, status, "
                + "applied_at, source, completion_source, completion_note, failure_reason, "
                + "notes) VALUES (?, ?, ?, ?, NULL, ?, NULL, NULL, NULL, ?)";
        KeyHolder keys = new GeneratedKeyHolder();
        try {
            jdbc.update(connection -> {
                PreparedStatement ps = connection.prepareStatement(sql, new String[] {"id"});
                ps.setLong(1, application.userId());
                ps.setLong(2, application.jobId());
                if (application.resumeVersionId() == null) {
                    ps.setNull(3, java.sql.Types.BIGINT);
                } else {
                    ps.setLong(3, application.resumeVersionId());
                }
                ps.setString(4, application.status().dbValue());
                ps.setString(5, application.source().dbValue());
                ps.setString(6, application.notes());
                return ps;
            }, keys);
        } catch (org.springframework.dao.DuplicateKeyException ex) {
            // UQ(user_id, job_id)：并发重复申请的最终保障（与前置检查语义一致）
            throw new BusinessException(ApiErrorCode.APPLICATION_ALREADY_EXISTS, null, ex);
        }
        long id = Objects.requireNonNull(keys.getKey(), "applications 插入后未取回主键").longValue();
        return findByIdAndUserId(id, application.userId())
                .orElseThrow(() -> new IllegalStateException("applications 插入后回读失败"));
    }

    @Override
    public Optional<Application> findByIdAndUserId(long id, long userId) {
        List<Application> rows = jdbc.query(
                "SELECT " + SELECT_COLUMNS + " FROM applications "
                        + "WHERE id = ? AND user_id = ? AND deleted_at IS NULL",
                mapper, id, userId);
        return rows.isEmpty() ? Optional.empty() : Optional.of(rows.get(0));
    }

    @Override
    public Optional<Application> findByUserIdAndJobId(long userId, long jobId) {
        List<Application> rows = jdbc.query(
                "SELECT " + SELECT_COLUMNS + " FROM applications "
                        + "WHERE user_id = ? AND job_id = ? AND deleted_at IS NULL",
                mapper, userId, jobId);
        return rows.isEmpty() ? Optional.empty() : Optional.of(rows.get(0));
    }

    /**
     * 补写简历版本绑定（E.11）：只在原值为 NULL 时生效，绝不覆盖已有绑定。
     * {@code WHERE} 带 {@code user_id} + {@code deleted_at IS NULL} 保持隔离。
     */
    @Override
    public int bindResumeVersionIfUnbound(long userId, long applicationId, long resumeVersionId) {
        return jdbc.update(
                "UPDATE applications SET resume_version_id = ? "
                        + "WHERE id = ? AND user_id = ? AND deleted_at IS NULL "
                        + "AND resume_version_id IS NULL",
                resumeVersionId, applicationId, userId);
    }

    @Override
    public Page findByUserId(long userId, Query query) {
        int safeSize = Math.min(Math.max(query.pageSize(), 1), 100);
        int offset = (Math.max(query.page(), 1) - 1) * safeSize;
        String where = "WHERE user_id = ? AND deleted_at IS NULL"
                + (query.status() == null ? "" : " AND status = ?");
        Object[] args = query.status() == null
                ? new Object[] {userId}
                : new Object[] {userId, query.status().dbValue()};
        Long total = jdbc.queryForObject(
                "SELECT COUNT(*) FROM applications " + where, Long.class, args);
        List<Application> items = jdbc.query(
                "SELECT " + SELECT_COLUMNS + " FROM applications " + where
                        + " ORDER BY id DESC LIMIT ? OFFSET ?",
                mapper, concat(args, safeSize, offset));
        return new Page(items, total == null ? 0 : total);
    }

    @Override
    public int softDelete(long userId, long id) {
        return jdbc.update(
                "UPDATE applications SET deleted_at = CURRENT_TIMESTAMP "
                        + "WHERE id = ? AND user_id = ? AND deleted_at IS NULL",
                id, userId);
    }

    /**
     * 非终态白名单（E.16 写路径条件更新用）：四个"仍可推进"的状态。
     * completed / failed / withdrawn 为终态，一律不在 WHERE 白名单内。
     */
    public static final String ACTIVE_STATUSES =
            "('drafted','reviewed','approved','user_action_required')";

    @Override
    public int markAppliedByUser(long userId, long applicationId, Instant appliedAt,
            String completionNote) {
        return jdbc.update(
                "UPDATE applications SET applied_at = ?, completion_source = 'user_reported', "
                        + "completion_note = ? WHERE user_id = ? AND id = ? AND deleted_at IS NULL "
                        + "AND applied_at IS NULL AND status IN " + ACTIVE_STATUSES,
                Timestamp.from(appliedAt), completionNote, userId, applicationId);
    }

    @Override
    public int reportTerminalOutcomeByUser(long userId, long applicationId,
            ApplicationStatus outcome, ApplicationEnums.CompletionSource completionSource,
            String completionNote, String failureReason) {
        return jdbc.update(
                "UPDATE applications SET status = ?, completion_source = ?, "
                        + "completion_note = ?, failure_reason = ? WHERE user_id = ? AND id = ? "
                        + "AND deleted_at IS NULL AND status IN " + ACTIVE_STATUSES,
                outcome.dbValue(),
                completionSource == null ? null : completionSource.dbValue(),
                completionNote, failureReason, userId, applicationId);
    }

    private Application map(ResultSet rs, int rowNum) throws SQLException {
        return new Application(
                rs.getLong("id"),
                rs.getLong("user_id"),
                rs.getLong("job_id"),
                rs.getObject("resume_version_id") == null
                        ? null : rs.getLong("resume_version_id"),
                ApplicationStatus.fromDbValue(rs.getString("status")),
                toInstant(rs.getTimestamp("applied_at")),
                ApplicationEnums.Source.fromDbValue(rs.getString("source")),
                rs.getString("completion_source") == null
                        ? null : ApplicationEnums.CompletionSource
                                .fromDbValue(rs.getString("completion_source")),
                rs.getString("completion_note"),
                rs.getString("failure_reason"),
                rs.getString("notes"),
                toInstant(rs.getTimestamp("created_at")),
                toInstant(rs.getTimestamp("updated_at")),
                toInstant(rs.getTimestamp("deleted_at")));
    }

    private static Instant toInstant(Timestamp timestamp) {
        return timestamp == null ? null : timestamp.toInstant();
    }

    private static Object[] concat(Object[] base, Object first, Object second) {
        Object[] result = new Object[base.length + 2];
        System.arraycopy(base, 0, result, 0, base.length);
        result[base.length] = first;
        result[base.length + 1] = second;
        return result;
    }
}
