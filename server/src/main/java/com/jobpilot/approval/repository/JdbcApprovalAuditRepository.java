package com.jobpilot.approval.repository;

import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.Timestamp;
import java.util.List;
import java.util.Map;
import java.util.Objects;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.jdbc.support.KeyHolder;

import tools.jackson.databind.json.JsonMapper;

/**
 * 审批审计的 JDBC 适配器（写 {@code action_logs}，{@code entity_type='approval'}；
 * E.7-D 实现，{@code app.persistence.mode=jdbc} 时装配）。
 *
 * <p>本类<b>无 Spring 类级注解</b>；由 {@code PersistenceConfiguration} 按属性显式选择，
 * 与内存实现互斥。
 *
 * <h2>只追加</h2>
 * <p>只有 INSERT 与 SELECT，没有任何 UPDATE/DELETE——审计的价值在于"记录真实发生过什么"，
 * 可改写就不叫审计。{@code clear()} 不在此实现（端口未声明）。
 *
 * <h2>不写敏感内容</h2>
 * <p>落库列仅 {@code user_id / action / entity_type / entity_id / content_hash / after_json}；
 * {@code after_json} 只放 {@code {"reason": "..."}} 这类固定原因串，
 * <b>不写材料正文、简历内容、令牌或密钥</b>。{@code ip/user_agent} 留空：
 * 当前调用链没有可靠来源，编造比留空更糟。
 *
 * <p>实际插入、JSON 列往返与 {@code entity_id BIGINT} 映射由
 * {@code ApprovalJdbcConcurrencyIntegrationTest} 覆盖（需真实 MySQL，未配置时跳过）。
 */
public class JdbcApprovalAuditRepository implements ApprovalAuditRepository {

    public static final String INSERT_SQL =
            "INSERT INTO action_logs (user_id, action, entity_type, entity_id, content_hash, "
                    + "after_json) VALUES (?, ?, ?, ?, ?, ?)";

    public static final String SELECT_COLUMNS =
            "id, user_id, action, entity_type, entity_id, content_hash, after_json, created_at";

    public static final String FIND_BY_USER_SQL =
            "SELECT " + SELECT_COLUMNS + " FROM action_logs "
                    + "WHERE user_id = ? AND entity_type = ? ORDER BY id ASC";

    public static final String FIND_BY_APPROVAL_SQL =
            "SELECT " + SELECT_COLUMNS + " FROM action_logs "
                    + "WHERE user_id = ? AND entity_type = ? AND entity_id = ? ORDER BY id ASC";

    private static final JsonMapper JSON = JsonMapper.builder().build();

    private final JdbcTemplate jdbc;

    private final java.time.Clock clock;

    public JdbcApprovalAuditRepository(JdbcTemplate jdbc, java.time.Clock clock) {
        this.jdbc = Objects.requireNonNull(jdbc, "jdbc 不能为 null");
        this.clock = Objects.requireNonNull(clock, "clock 不能为 null");
    }

    @Override
    public Entry append(long userId, String action, long approvalId, String contentHash,
                        String reason) {
        String afterJson = reason == null ? null : JSON.writeValueAsString(Map.of("reason", reason));
        KeyHolder keys = new GeneratedKeyHolder();
        jdbc.update(connection -> {
            PreparedStatement ps = connection.prepareStatement(INSERT_SQL, new String[] {"id"});
            ps.setLong(1, userId);
            ps.setString(2, action);
            ps.setString(3, ENTITY_APPROVAL);
            ps.setLong(4, approvalId);
            ps.setString(5, contentHash);
            ps.setString(6, afterJson);
            return ps;
        }, keys);
        long id = Objects.requireNonNull(keys.getKey(), "数据库未返回自增主键").longValue();
        return new Entry(id, userId, action, ENTITY_APPROVAL, approvalId, contentHash,
                clock.instant(), reason);
    }

    @Override
    public List<Entry> forUser(long userId) {
        return List.copyOf(jdbc.query(FIND_BY_USER_SQL, mapper(), userId, ENTITY_APPROVAL));
    }

    @Override
    public List<Entry> forApproval(long userId, long approvalId) {
        return List.copyOf(jdbc.query(FIND_BY_APPROVAL_SQL, mapper(),
                userId, ENTITY_APPROVAL, approvalId));
    }

    private RowMapper<Entry> mapper() {
        return (ResultSet rs, int rowNum) -> new Entry(
                rs.getLong("id"),
                rs.getLong("user_id"),
                rs.getString("action"),
                rs.getString("entity_type"),
                rs.getLong("entity_id"),
                rs.getString("content_hash"),
                toInstant(rs.getTimestamp("created_at")),
                readReason(rs.getString("after_json")));
    }

    /** {@code after_json} → reason（缺键/非对象一律 null：审计读取不应因历史脏数据失败）。 */
    static String readReason(String afterJson) {
        if (afterJson == null || afterJson.isBlank()) {
            return null;
        }
        Object parsed = JSON.readValue(afterJson, Map.class);
        if (parsed instanceof Map<?, ?> map && map.get("reason") instanceof String reason) {
            return reason;
        }
        return null;
    }

    private static java.time.Instant toInstant(Timestamp timestamp) {
        return timestamp == null ? null : timestamp.toInstant();
    }
}
