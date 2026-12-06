package com.jobpilot.application.repository;

import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Objects;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.jdbc.support.KeyHolder;

import tools.jackson.databind.json.JsonMapper;

/**
 * {@link ApplicationProgressAuditLog} 的 JDBC 适配器（写 {@code action_logs}，
 * {@code entity_type='application'}；E.16 实现，{@code app.persistence.mode=jdbc} 时装配）。
 *
 * <p>模式与 {@code JdbcApprovalAuditRepository} 一致：只追加（INSERT/SELECT，无
 * UPDATE/DELETE）；{@code after_json} 只放稳定键值串（{@code {"summary": "..."}}），
 * <b>不写用户备注正文、简历内容、令牌或密钥</b>；{@code ip/user_agent} 留空。
 *
 * <p>真实插入与 JSON 往返由 JDBC 集成测试覆盖（需真实 MySQL，未配置时跳过）。
 */
public class JdbcApplicationProgressAuditLog implements ApplicationProgressAuditLog {

    public static final String INSERT_SQL =
            "INSERT INTO action_logs (user_id, action, entity_type, entity_id, after_json) "
                    + "VALUES (?, ?, ?, ?, ?)";

    public static final String SELECT_COLUMNS =
            "id, user_id, action, entity_type, entity_id, after_json, created_at";

    public static final String FIND_BY_USER_SQL =
            "SELECT " + SELECT_COLUMNS + " FROM action_logs "
                    + "WHERE user_id = ? AND entity_type = ? ORDER BY id ASC";

    public static final String FIND_BY_APPLICATION_SQL =
            "SELECT " + SELECT_COLUMNS + " FROM action_logs "
                    + "WHERE user_id = ? AND entity_type = ? AND entity_id = ? ORDER BY id ASC";

    private static final JsonMapper JSON = JsonMapper.builder().build();

    private final JdbcTemplate jdbc;

    private final Clock clock;

    public JdbcApplicationProgressAuditLog(JdbcTemplate jdbc, Clock clock) {
        this.jdbc = Objects.requireNonNull(jdbc, "jdbc 不能为 null");
        this.clock = Objects.requireNonNull(clock, "clock 不能为 null");
    }

    @Override
    public Entry append(long userId, String action, long applicationId, String summary) {
        String afterJson = summary == null ? null : JSON.writeValueAsString(Map.of("summary", summary));
        KeyHolder keys = new GeneratedKeyHolder();
        jdbc.update(connection -> {
            PreparedStatement ps = connection.prepareStatement(INSERT_SQL, new String[] {"id"});
            ps.setLong(1, userId);
            ps.setString(2, action);
            ps.setString(3, ENTITY_APPLICATION);
            ps.setLong(4, applicationId);
            ps.setString(5, afterJson);
            return ps;
        }, keys);
        long id = Objects.requireNonNull(keys.getKey(), "数据库未返回自增主键").longValue();
        return new Entry(id, userId, action, ENTITY_APPLICATION, applicationId,
                clock.instant(), summary);
    }

    @Override
    public List<Entry> forUser(long userId) {
        return List.copyOf(jdbc.query(FIND_BY_USER_SQL, mapper(), userId, ENTITY_APPLICATION));
    }

    @Override
    public List<Entry> forApplication(long userId, long applicationId) {
        return List.copyOf(jdbc.query(FIND_BY_APPLICATION_SQL, mapper(),
                userId, ENTITY_APPLICATION, applicationId));
    }

    private RowMapper<Entry> mapper() {
        return (ResultSet rs, int rowNum) -> new Entry(
                rs.getLong("id"),
                rs.getLong("user_id"),
                rs.getString("action"),
                rs.getString("entity_type"),
                rs.getLong("entity_id"),
                toInstant(rs.getTimestamp("created_at")),
                readSummary(rs.getString("after_json")));
    }

    /** {@code after_json} → summary（缺键/非对象一律 null：审计读取不因历史脏数据失败）。 */
    static String readSummary(String afterJson) {
        if (afterJson == null || afterJson.isBlank()) {
            return null;
        }
        Object parsed = JSON.readValue(afterJson, Map.class);
        if (parsed instanceof Map<?, ?> map && map.get("summary") instanceof String summary) {
            return summary;
        }
        return null;
    }

    private static Instant toInstant(Timestamp timestamp) {
        return timestamp == null ? null : timestamp.toInstant();
    }
}
