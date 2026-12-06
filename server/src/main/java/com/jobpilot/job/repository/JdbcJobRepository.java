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

import com.jobpilot.job.domain.Job;
import com.jobpilot.job.domain.JobLifecycleStatus;

/**
 * {@link JobRepository} 的 JDBC 实现（E.3-B）。
 *
 * <p>列清单 = ddl-spec §3.9；{@code raw_payload} 不参与（手动导入为 NULL，本期无消费方）。
 * 所有读写都带 {@code user_id}，软删除行（{@code deleted_at IS NOT NULL}）不可见。
 * {@code updated_at} 由数据库自动维护（与 E.3-A1 U-4 同一方案），INSERT/UPDATE 均不传该列。
 */
@Repository
public class JdbcJobRepository implements JobRepository {

    private static final String SELECT_COLUMNS = "id, user_id, source_platform, source_job_id, "
            + "canonical_url, dedupe_key, title, company, company_normalized, location, salary_text, "
            + "jd_text, jd_text_hash, lifecycle_status, first_seen, last_seen, source_url, "
            + "created_at, updated_at, deleted_at";

    private final JdbcTemplate jdbc;

    private final RowMapper<Job> mapper = this::map;

    public JdbcJobRepository(JdbcTemplate jdbc) {
        this.jdbc = Objects.requireNonNull(jdbc, "jdbc 不能为 null");
    }

    @Override
    public Job insert(NewJob newJob) {
        KeyHolder keyHolder = new GeneratedKeyHolder();
        jdbc.update(con -> {
            var ps = con.prepareStatement(
                    "INSERT INTO jobs (user_id, source_platform, source_job_id, dedupe_key, title, "
                            + "company, company_normalized, location, salary_text, jd_text, "
                            + "jd_text_hash, lifecycle_status, first_seen, last_seen, source_url, created_at) "
                            + "VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, NOW(), NOW(), ?, NOW())",
                    Statement.RETURN_GENERATED_KEYS);
            ps.setLong(1, newJob.userId());
            ps.setString(2, newJob.sourcePlatform());
            ps.setString(3, newJob.sourceJobId());
            ps.setString(4, newJob.dedupeKey());
            ps.setString(5, newJob.title());
            ps.setString(6, newJob.company());
            ps.setString(7, newJob.companyNormalized());
            ps.setString(8, newJob.location());
            ps.setString(9, newJob.salaryText());
            ps.setString(10, newJob.jdText());
            ps.setString(11, newJob.jdTextHash());
            ps.setString(12, newJob.lifecycleStatus().dbValue());
            ps.setString(13, newJob.sourceUrl());
            return ps;
        }, keyHolder);
        Number key = keyHolder.getKey();
        if (key == null) {
            throw new IllegalStateException("jobs 插入后未取回自增主键");
        }
        return findByIdAndUserId(key.longValue(), newJob.userId())
                .orElseThrow(() -> new IllegalStateException("jobs 插入后回读失败"));
    }

    @Override
    public Optional<Job> findByIdAndUserId(long id, long userId) {
        requirePositive(id, "id");
        requirePositive(userId, "userId");
        List<Job> rows = jdbc.query(
                "SELECT " + SELECT_COLUMNS + " FROM jobs "
                        + "WHERE id = ? AND user_id = ? AND deleted_at IS NULL",
                mapper, id, userId);
        return rows.isEmpty() ? Optional.empty() : Optional.of(rows.get(0));
    }

    @Override
    public Page findByUserId(long userId, Query query) {
        requirePositive(userId, "userId");
        String statusClause = query.statusFilter() == null ? "" : " AND lifecycle_status = ?";
        // E.11 / E11-2：关键词在数据库侧过滤（title / company 包含匹配）。
        // 用户输入只作为参数绑定，% / _ / \ 先转义，避免"输入 % 就匹配全部"或注入通配符。
        String keywordClause = query.keyword() == null
                ? ""
                : " AND (title LIKE ? ESCAPE '\\\\' OR company LIKE ? ESCAPE '\\\\')";
        String where = "FROM jobs WHERE user_id = ? AND deleted_at IS NULL"
                + statusClause + keywordClause;

        java.util.List<Object> countArgs = new java.util.ArrayList<>();
        countArgs.add(userId);
        if (query.statusFilter() != null) {
            countArgs.add(query.statusFilter().dbValue());
        }
        if (query.keyword() != null) {
            String pattern = likePattern(query.keyword());
            countArgs.add(pattern);
            countArgs.add(pattern);
        }
        Long total = jdbc.queryForObject("SELECT COUNT(*) " + where, Long.class, countArgs.toArray());

        // 排序列来自 service 的白名单映射（非用户原始串），不存在注入面
        String order = " ORDER BY " + query.sortColumn() + (query.ascending() ? " ASC" : " DESC")
                + ", id DESC LIMIT ? OFFSET ?";
        java.util.List<Object> args = new java.util.ArrayList<>(countArgs);
        args.add(query.pageSize());
        args.add((long) (query.page() - 1) * query.pageSize());
        List<Job> items = jdbc.query("SELECT " + SELECT_COLUMNS + " " + where + order, mapper,
                args.toArray());
        return new Page(items, total == null ? 0 : total);
    }

    /**
     * LIKE 模式串：转义 {@code \}、{@code %}、{@code _}，再包成 {@code %...%}。
     *
     * <p>转义字符用反斜杠（SQL 里写作 {@code ESCAPE '\\'}）；转义顺序必须先转义反斜杠本身，
     * 否则会把后续插入的转义符再转一次。
     */
    static String likePattern(String keyword) {
        String escaped = keyword
                .replace("\\", "\\\\")
                .replace("%", "\\%")
                .replace("_", "\\_");
        return "%" + escaped + "%";
    }

    @Override
    public Optional<Job> findByUserIdAndDedupeKey(long userId, String dedupeKey) {
        List<Job> rows = jdbc.query(
                "SELECT " + SELECT_COLUMNS + " FROM jobs "
                        + "WHERE user_id = ? AND dedupe_key = ? AND deleted_at IS NULL",
                mapper, userId, dedupeKey);
        return rows.isEmpty() ? Optional.empty() : Optional.of(rows.get(0));
    }

    @Override
    public void updateContent(long userId, long jobId, ContentUpdate update) {
        jdbc.update(
                "UPDATE jobs SET title = ?, company = ?, company_normalized = ?, dedupe_key = ?, "
                        + "location = ?, salary_text = ?, jd_text = ?, jd_text_hash = ?, "
                        + "source_platform = ?, source_url = ? "
                        + "WHERE user_id = ? AND id = ? AND deleted_at IS NULL",
                update.title(), update.company(), update.companyNormalized(), update.dedupeKey(),
                update.location(), update.salaryText(), update.jdText(), update.jdTextHash(),
                update.sourcePlatform(), update.sourceUrl(), userId, jobId);
    }

    @Override
    public void updateStatus(long userId, long jobId, JobLifecycleStatus status) {
        jdbc.update(
                "UPDATE jobs SET lifecycle_status = ? WHERE user_id = ? AND id = ? AND deleted_at IS NULL",
                status.dbValue(), userId, jobId);
    }

    private static void requirePositive(long value, String name) {
        if (value <= 0) {
            throw new IllegalArgumentException(name + " 必须为正整数");
        }
    }

    private Job map(ResultSet rs, int rowNum) throws SQLException {
        return new Job(
                rs.getLong("id"),
                rs.getLong("user_id"),
                rs.getString("source_platform"),
                rs.getString("source_job_id"),
                rs.getString("canonical_url"),
                rs.getString("dedupe_key"),
                rs.getString("title"),
                rs.getString("company"),
                rs.getString("company_normalized"),
                rs.getString("location"),
                rs.getString("salary_text"),
                rs.getString("jd_text"),
                rs.getString("jd_text_hash"),
                JobLifecycleStatus.fromDbValue(rs.getString("lifecycle_status")),
                toInstant(rs.getTimestamp("first_seen")),
                toInstant(rs.getTimestamp("last_seen")),
                rs.getString("source_url"),
                toInstant(rs.getTimestamp("created_at")),
                toInstant(rs.getTimestamp("updated_at")),
                toInstant(rs.getTimestamp("deleted_at")));
    }

    private static Instant toInstant(Timestamp timestamp) {
        return timestamp == null ? null : timestamp.toInstant();
    }
}
