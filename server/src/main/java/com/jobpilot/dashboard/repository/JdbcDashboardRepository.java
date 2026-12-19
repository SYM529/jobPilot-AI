package com.jobpilot.dashboard.repository;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

/**
 * 工作台统计的 JDBC 实现（E.11 / E11-1）。
 *
 * <p><b>只读</b>：全部语句都是聚合 {@code SELECT}，没有写操作、没有锁、不开启事务。
 * 每条语句都带 {@code user_id = ?}，跨用户在 SQL 层就查不到。
 *
 * <p><b>口径与索引</b>：
 * <ul>
 *   <li>职位计数走 {@code idx_user_status (user_id, lifecycle_status)}（V7），
 *       一次扫描用 {@code SUM(CASE ...)} 取 total/active/closed，避免三次往返；</li>
 *   <li>{@code job_matches} 按 {@code user_id} 过滤（V9 有 {@code idx_user}）；</li>
 *   <li>"最新一次匹配"用窗口函数 {@code ROW_NUMBER() OVER (PARTITION BY job_id
 *       ORDER BY id DESC)} 取每个职位最新一行，取 {@code rn = 1} 计数——
 *       一次扫描完成，替代原来的 {@code NOT EXISTS} 相关子查询（配合 V24 覆盖索引）；</li>
 *   <li>{@code applications} 按 {@code (user_id, status)} 过滤（V15 有 {@code idx_user_status}）。</li>
 * </ul>
 *
 * <p>真实 SQL 由工作台真实链路与标准测试库验证；SQL 正确性以运行结果为准。
 */
@Repository
public class JdbcDashboardRepository implements DashboardRepository {

    /** 职位计数：一次取 total / active / closed（SUM 在空集返回 NULL，用 COALESCE 兜底）。 */
    static final String JOB_COUNTS_SQL =
            "SELECT COUNT(*) AS total, "
                    + "COALESCE(SUM(CASE WHEN lifecycle_status = 'active' THEN 1 ELSE 0 END), 0) "
                    + "AS active, "
                    + "COALESCE(SUM(CASE WHEN lifecycle_status = 'closed' THEN 1 ELSE 0 END), 0) "
                    + "AS closed "
                    + "FROM jobs WHERE user_id = ? AND deleted_at IS NULL";

    /** 至少有一条匹配记录的职位数（去重）。 */
    static final String MATCHED_JOB_COUNT_SQL =
            "SELECT COUNT(DISTINCT job_id) FROM job_matches WHERE user_id = ?";

    /** 最新一次匹配判定为 matched 的职位数：每个 job_id 取 id 最大的一行再判定（不引入分数阈值）。 */
    static final String HIGH_MATCH_JOB_COUNT_SQL =
            "SELECT COUNT(*) FROM ("
                    + "SELECT verdict, ROW_NUMBER() OVER (PARTITION BY job_id ORDER BY id DESC) AS rn "
                    + "FROM job_matches WHERE user_id = ?"
                    + ") latest WHERE latest.rn = 1 AND latest.verdict = 'matched'";

    /** 匹配记录总数。 */
    static final String MATCH_TOTAL_SQL =
            "SELECT COUNT(*) FROM job_matches WHERE user_id = ?";

    /** 草稿状态申请数（材料待处理）。 */
    static final String DRAFT_APPLICATION_COUNT_SQL =
            "SELECT COUNT(*) FROM applications "
                    + "WHERE user_id = ? AND status = 'drafted' AND deleted_at IS NULL";

    private final JdbcTemplate jdbc;

    public JdbcDashboardRepository(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    public Counts counts(long userId) {
        JobCounts jobs = jdbc.queryForObject(JOB_COUNTS_SQL, (rs, rowNum) -> new JobCounts(
                rs.getLong("total"), rs.getLong("active"), rs.getLong("closed")), userId);

        return new Counts(
                jobs == null ? 0L : jobs.total(),
                jobs == null ? 0L : jobs.active(),
                jobs == null ? 0L : jobs.closed(),
                count(MATCHED_JOB_COUNT_SQL, userId),
                count(HIGH_MATCH_JOB_COUNT_SQL, userId),
                count(MATCH_TOTAL_SQL, userId),
                count(DRAFT_APPLICATION_COUNT_SQL, userId));
    }

    private long count(String sql, long userId) {
        Long value = jdbc.queryForObject(sql, Long.class, userId);
        return value == null ? 0L : value;
    }

    /** {@link #JOB_COUNTS_SQL} 的单行结果。 */
    private record JobCounts(long total, long active, long closed) {
    }
}
