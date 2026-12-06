package com.jobpilot.job.repository;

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

import com.jobpilot.job.domain.JobFieldProvenance;
import com.jobpilot.job.domain.ProvenanceSourceType;

/**
 * {@link JobProvenanceRepository} 的 JDBC 实现（E.3-B）。
 *
 * <p>{@code is_current} 用 TINYINT(1)；{@code current_field} 是数据库生成列，
 * 本实现<b>不写</b>（由 MySQL 计算），唯一索引 {@code uk_current} 保证同字段只有一条 current。
 * {@code changed_by} 未实现（Q-14 待决，见 E.3-B 未实现边界报告）。
 */
@Repository
public class JdbcJobProvenanceRepository implements JobProvenanceRepository {

    private static final String SELECT_COLUMNS = "id, user_id, job_id, field_name, "
            + "field_value_text, source_type, source_ref, version_no, changed_at, is_current";

    private final JdbcTemplate jdbc;

    private final RowMapper<JobFieldProvenance> mapper = this::map;

    public JdbcJobProvenanceRepository(JdbcTemplate jdbc) {
        this.jdbc = Objects.requireNonNull(jdbc, "jdbc 不能为 null");
    }

    @Override
    public JobFieldProvenance insert(long userId, long jobId, String fieldName,
            String fieldValueText, ProvenanceSourceType sourceType, String sourceRef,
            int versionNo, boolean current) {
        KeyHolder keyHolder = new GeneratedKeyHolder();
        jdbc.update(con -> {
            var ps = con.prepareStatement(
                    "INSERT INTO job_field_provenance "
                            + "(user_id, job_id, field_name, field_value_text, source_type, source_ref, "
                            + "version_no, changed_at, is_current) "
                            + "VALUES (?, ?, ?, ?, ?, ?, ?, NOW(), ?)",
                    Statement.RETURN_GENERATED_KEYS);
            ps.setLong(1, userId);
            ps.setLong(2, jobId);
            ps.setString(3, fieldName);
            ps.setString(4, fieldValueText);
            ps.setString(5, sourceType.dbValue());
            ps.setString(6, sourceRef);
            ps.setInt(7, versionNo);
            ps.setBoolean(8, current);
            return ps;
        }, keyHolder);
        Number key = keyHolder.getKey();
        if (key == null) {
            throw new IllegalStateException("job_field_provenance 插入后未取回自增主键");
        }
        return new JobFieldProvenance(
                key.longValue(), userId, jobId, fieldName, fieldValueText, sourceType,
                sourceRef, versionNo, Instant.now(), current);
    }

    @Override
    public void deactivateCurrent(long userId, long jobId, String fieldName) {
        jdbc.update(
                "UPDATE job_field_provenance SET is_current = 0 "
                        + "WHERE user_id = ? AND job_id = ? AND field_name = ? AND is_current = 1",
                userId, jobId, fieldName);
    }

    @Override
    public List<JobFieldProvenance> findCurrentByJob(long userId, long jobId) {
        return jdbc.query(
                "SELECT " + SELECT_COLUMNS + " FROM job_field_provenance "
                        + "WHERE user_id = ? AND job_id = ? AND is_current = 1 ORDER BY field_name ASC",
                mapper, userId, jobId);
    }

    @Override
    public int nextVersionNo(long userId, long jobId, String fieldName) {
        Integer next = jdbc.queryForObject(
                "SELECT COALESCE(MAX(version_no), 0) + 1 FROM job_field_provenance "
                        + "WHERE user_id = ? AND job_id = ? AND field_name = ?",
                Integer.class, userId, jobId, fieldName);
        return next == null ? 1 : next;
    }

    @Override
    public Optional<JobFieldProvenance> findCurrentByJobAndField(long userId, long jobId, String fieldName) {
        List<JobFieldProvenance> rows = jdbc.query(
                "SELECT " + SELECT_COLUMNS + " FROM job_field_provenance "
                        + "WHERE user_id = ? AND job_id = ? AND field_name = ? AND is_current = 1",
                mapper, userId, jobId, fieldName);
        return rows.isEmpty() ? Optional.empty() : Optional.of(rows.get(0));
    }

    private JobFieldProvenance map(ResultSet rs, int rowNum) throws SQLException {
        return new JobFieldProvenance(
                rs.getLong("id"),
                rs.getLong("user_id"),
                rs.getLong("job_id"),
                rs.getString("field_name"),
                rs.getString("field_value_text"),
                ProvenanceSourceType.fromDbValue(rs.getString("source_type")),
                rs.getString("source_ref"),
                rs.getInt("version_no"),
                toInstant(rs.getTimestamp("changed_at")),
                rs.getBoolean("is_current"));
    }

    private static Instant toInstant(Timestamp timestamp) {
        return timestamp == null ? null : timestamp.toInstant();
    }
}
