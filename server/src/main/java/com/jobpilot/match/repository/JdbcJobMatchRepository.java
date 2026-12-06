package com.jobpilot.match.repository;

import java.sql.Statement;
import java.sql.Timestamp;
import java.util.List;
import java.util.Objects;
import java.util.Optional;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.jdbc.support.KeyHolder;
import org.springframework.stereotype.Repository;

import com.jobpilot.match.domain.JobMatch;
import com.jobpilot.match.domain.MatchVerdict;

/**
 * {@link JobMatchRepository} 的 JDBC 实现（E.4-A）。
 *
 * <p>列清单 = ddl-spec §3.11。{@code created_at} 用 {@code NOW()}（数据库时钟，UTC），
 * 不传应用时间——与 jobs/resumes 的既有约定一致。
 *
 * <p><b>状态</b>：Q-15/Q-16/FK 已于 E.4-B 经用户正式裁决（V9 建表 + V10/V11 增量落实），
 * 迁移已执行到 V21；真实 SQL 由 {@code JdbcJobMatchRepositoryTest} 覆盖
 * （需真实 MySQL，未配置时跳过）。
 */
@Repository
public class JdbcJobMatchRepository implements JobMatchRepository {

    private static final String SELECT_COLUMNS = "id, user_id, job_id, resume_id, "
            + "resume_version_id, score_total, dim_scores, verdict, reasons, gaps, hard_gates, "
            + "model_version, weight_config_version, created_at";

    private final JdbcTemplate jdbc;

    private final RowMapper<JobMatch> mapper = this::map;

    public JdbcJobMatchRepository(JdbcTemplate jdbc) {
        this.jdbc = Objects.requireNonNull(jdbc, "jdbc 不能为 null");
    }

    @Override
    public JobMatch insert(NewMatch match) {
        KeyHolder keyHolder = new GeneratedKeyHolder();
        jdbc.update(con -> {
            var ps = con.prepareStatement(
                    "INSERT INTO job_matches (user_id, job_id, resume_id, resume_version_id, "
                            + "score_total, dim_scores, verdict, reasons, gaps, hard_gates, "
                            + "model_version, weight_config_version, created_at) "
                            + "VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, NOW())",
                    Statement.RETURN_GENERATED_KEYS);
            ps.setLong(1, match.userId());
            ps.setLong(2, match.jobId());
            ps.setLong(3, match.resumeId());
            ps.setLong(4, match.resumeVersionId());
            // Q-15 已批准 score_total 可空：无法计算时写 NULL，不再用 0.000 占位。
            // 用 setBigDecimal 而不是 setDouble：列是 DECIMAL(6,3)，走二进制浮点会引入
            // 61.499999999999996 这类尾数误差（驱动虽会舍入，但行为不该依赖驱动实现）。
            if (match.scoreTotal() == null) {
                ps.setNull(5, java.sql.Types.DECIMAL);
            } else {
                ps.setBigDecimal(5, match.scoreTotal());
            }
            ps.setString(6, match.dimScores());
            ps.setString(7, match.verdict().dbValue());
            ps.setString(8, match.reasons());
            ps.setString(9, match.gaps());
            ps.setString(10, match.hardGates());
            ps.setString(11, match.modelVersion());
            ps.setString(12, match.weightConfigVersion());
            return ps;
        }, keyHolder);
        Number key = keyHolder.getKey();
        if (key == null) {
            throw new IllegalStateException("job_matches 插入后未取回自增主键");
        }
        return findByIdAndUserId(key.longValue(), match.userId())
                .orElseThrow(() -> new IllegalStateException("job_matches 插入后回读失败"));
    }

    @Override
    public Optional<JobMatch> findByIdAndUserId(long id, long userId) {
        requirePositive(id, "id");
        requirePositive(userId, "userId");
        List<JobMatch> rows = jdbc.query(
                "SELECT " + SELECT_COLUMNS + " FROM job_matches WHERE id = ? AND user_id = ?",
                mapper, id, userId);
        return rows.isEmpty() ? Optional.empty() : Optional.of(rows.get(0));
    }

    @Override
    public Optional<JobMatch> findByKey(
            long userId, long jobId, long resumeVersionId, String modelVersion, String weightConfigVersion) {
        requirePositive(userId, "userId");
        List<JobMatch> rows = jdbc.query(
                "SELECT " + SELECT_COLUMNS + " FROM job_matches "
                        + "WHERE user_id = ? AND job_id = ? AND resume_version_id = ? "
                        + "AND model_version = ? AND weight_config_version = ?",
                mapper, userId, jobId, resumeVersionId, modelVersion, weightConfigVersion);
        return rows.isEmpty() ? Optional.empty() : Optional.of(rows.get(0));
    }

    @Override
    public Page findByUserId(long userId, Query query) {
        requirePositive(userId, "userId");
        String where = "FROM job_matches WHERE user_id = ?"
                + (query.jobId() == null ? "" : " AND job_id = ?");
        Object[] countArgs = query.jobId() == null
                ? new Object[] {userId}
                : new Object[] {userId, query.jobId()};
        Long total = jdbc.queryForObject("SELECT COUNT(*) " + where, Long.class, countArgs);

        String sql = "SELECT " + SELECT_COLUMNS + " " + where
                + " ORDER BY created_at DESC, id DESC LIMIT ? OFFSET ?";
        Object[] args = query.jobId() == null
                ? new Object[] {userId, query.pageSize(), (long) (query.page() - 1) * query.pageSize()}
                : new Object[] {userId, query.jobId(), query.pageSize(),
                        (long) (query.page() - 1) * query.pageSize()};
        List<JobMatch> items = jdbc.query(sql, mapper, args);
        return new Page(items, total == null ? 0 : total);
    }

    private JobMatch map(java.sql.ResultSet rs, int rowNum) throws java.sql.SQLException {
        Timestamp createdAt = rs.getTimestamp("created_at");
        return new JobMatch(
                rs.getLong("id"),
                rs.getLong("user_id"),
                rs.getLong("job_id"),
                rs.getLong("resume_id"),
                rs.getLong("resume_version_id"),
                // NULL = 无法计算（Q-15），必须保留 null，不能读成 0。
                // 用 getBigDecimal 保留列上的三位小数（61.500），不让它退化成 double 的 61.5。
                rs.getBigDecimal("score_total"),
                MatchVerdict.fromDbValue(rs.getString("verdict")),
                rs.getString("dim_scores"),
                rs.getString("reasons"),
                rs.getString("gaps"),
                rs.getString("hard_gates"),
                rs.getString("model_version"),
                rs.getString("weight_config_version"),
                createdAt == null ? null : createdAt.toInstant());
    }

    private static void requirePositive(long value, String field) {
        if (value <= 0) {
            throw new IllegalArgumentException(field + " 必须为正整数");
        }
    }
}
