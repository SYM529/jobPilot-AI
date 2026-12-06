package com.jobpilot.resume.repository;

import java.sql.Timestamp;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

/**
 * {@link ResumeStatsRepository} 的 JDBC 实现（E.12）。
 *
 * <p>两条语句都是<b>只读聚合</b>，一次取回一批（避免逐条版本查询造成 N+1）：
 * <ol>
 *   <li>{@code resume_versions} 按 {@code resume_id} 分组：版本数、最大版本号、最近创建时间；</li>
 *   <li>{@code claim_evidence} 按 {@code resume_version_id} 分组：当前有效证据数、
 *       这些证据指向的不同事实数。</li>
 * </ol>
 *
 * <p><b>为什么证据统计要加 {@code superseded_by_evidence_id IS NULL}</b>：
 * 已被替代的证据属于历史追溯，不代表该版本<b>当前</b>支撑的事实；
 * 计入会让"该版本支撑 3 条事实"这种数字随历史累积而虚高。
 *
 * <p><b>为什么用 {@code COUNT(DISTINCT claim_id)}</b>：一条事实可以有多条当前证据
 * （例如同一段区间被两条不同事实引用），此时 {@code COUNT(*)} 会大于事实数。
 *
 * <p><b>隔离</b>：两条语句都带 {@code user_id = ?}；主键集合为空时直接返回空 Map，
 * 不发起 {@code IN ()} 这种语法非法查询。
 */
@Repository
public class JdbcResumeStatsRepository implements ResumeStatsRepository {

    public static final String VERSION_STATS_SQL =
            "SELECT resume_id, COUNT(*) AS version_count, MAX(version_no) AS latest_version_no, "
                    + "MAX(created_at) AS last_version_at "
                    + "FROM resume_versions WHERE user_id = ? AND resume_id IN (%s) "
                    + "GROUP BY resume_id";

    public static final String EVIDENCE_STATS_SQL =
            "SELECT resume_version_id, COUNT(*) AS evidence_count, "
                    + "COUNT(DISTINCT claim_id) AS claim_count "
                    + "FROM claim_evidence WHERE user_id = ? AND resume_version_id IN (%s) "
                    + "AND superseded_by_evidence_id IS NULL "
                    + "GROUP BY resume_version_id";

    private final JdbcTemplate jdbc;

    public JdbcResumeStatsRepository(JdbcTemplate jdbc) {
        this.jdbc = Objects.requireNonNull(jdbc, "jdbc 不能为 null");
    }

    @Override
    public Map<Long, VersionStats> versionStatsByResume(long userId, Collection<Long> resumeIds) {
        Map<Long, VersionStats> stats = new HashMap<>();
        if (resumeIds == null || resumeIds.isEmpty()) {
            return stats;
        }
        String sql = String.format(VERSION_STATS_SQL, placeholders(resumeIds.size()));
        Object[] args = args(userId, resumeIds);
        List<Map<String, Object>> rows = jdbc.queryForList(sql, args);
        for (Map<String, Object> row : rows) {
            long resumeId = ((Number) row.get("resume_id")).longValue();
            int count = ((Number) row.get("version_count")).intValue();
            Number latest = (Number) row.get("latest_version_no");
            Instant lastAt = toInstant(row.get("last_version_at"));
            stats.put(resumeId, new VersionStats(
                    count,
                    latest == null ? null : latest.intValue(),
                    lastAt));
        }
        return stats;
    }

    /**
     * 兼容不同 JDBC 驱动的 DATETIME 返回类型。
     *
     * <p>MySQL Connector/J 在 {@code queryForList} 下可能返回
     * {@link LocalDateTime}（无时区）或 {@link Timestamp}；直接强转会
     * {@code ClassCastException}。数据库会话时区固定 UTC（ADR-003），因此
     * {@code LocalDateTime} 按 UTC 解释。
     */
    private static Instant toInstant(Object value) {
        if (value == null) {
            return null;
        }
        if (value instanceof Timestamp timestamp) {
            return timestamp.toInstant();
        }
        if (value instanceof LocalDateTime localDateTime) {
            return localDateTime.toInstant(ZoneOffset.UTC);
        }
        if (value instanceof Instant instant) {
            return instant;
        }
        throw new IllegalStateException("无法识别的 DATETIME 返回类型："
                + value.getClass().getName());
    }

    @Override
    public Map<Long, EvidenceStats> evidenceStatsByVersion(long userId, Collection<Long> versionIds) {
        Map<Long, EvidenceStats> stats = new HashMap<>();
        if (versionIds == null || versionIds.isEmpty()) {
            return stats;
        }
        String sql = String.format(EVIDENCE_STATS_SQL, placeholders(versionIds.size()));
        Object[] args = args(userId, versionIds);
        List<Map<String, Object>> rows = jdbc.queryForList(sql, args);
        for (Map<String, Object> row : rows) {
            Number versionId = (Number) row.get("resume_version_id");
            if (versionId == null) {
                continue; // 用户陈述证据（resume_version_id IS NULL）不会出现在分组里，防御性跳过
            }
            stats.put(versionId.longValue(), new EvidenceStats(
                    ((Number) row.get("evidence_count")).intValue(),
                    ((Number) row.get("claim_count")).intValue()));
        }
        return stats;
    }

    private static String placeholders(int size) {
        return String.join(", ", java.util.Collections.nCopies(size, "?"));
    }

    private static Object[] args(long userId, Collection<Long> ids) {
        Object[] args = new Object[ids.size() + 1];
        args[0] = userId;
        int index = 1;
        for (Long id : ids) {
            args[index++] = id;
        }
        return args;
    }
}
