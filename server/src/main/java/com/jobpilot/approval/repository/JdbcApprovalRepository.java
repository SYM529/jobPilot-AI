package com.jobpilot.approval.repository;

import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.Timestamp;
import java.sql.Types;
import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.Objects;
import java.util.Optional;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.jdbc.support.KeyHolder;

import com.jobpilot.approval.domain.Approval;
import com.jobpilot.approval.domain.ApprovalStatus;
import com.jobpilot.application.domain.ApplicationVersionKind;

/**
 * {@code approvals}（V18）的 JDBC 适配器（E.7-D 实现，<b>尚未装配</b>）。
 *
 * <p>未装配原因：V18 未执行、无数据库可连，且同一接口已有内存实现——加 Spring 注解
 * 会造成注入歧义。本类<b>无任何注解</b>；切换需在配置类中按属性显式选择，
 * 并先完成"迁移已执行 + 联调验证"。在切换前审批仍是
 * {@code persistence=in_memory} / {@code reliable=false}。
 *
 * <h2>并发控制（不用 JVM 锁）</h2>
 * <p>消费与作废都是<b>单条条件 UPDATE</b>：
 * <pre>
 *   消费：UPDATE approvals SET status='consumed', consumed_at=?
 *         WHERE id=? AND user_id=? AND status=? AND consumed_at IS NULL
 *           AND (expires_at IS NULL OR expires_at &gt; ?)
 *   作废：UPDATE approvals SET status='voided'
 *         WHERE id=? AND user_id=? AND status=?
 * </pre>
 * 返回受影响行数 1/0——多实例并发下语义成立（不依赖 {@code synchronized}）。
 * 过期条件写进 SQL 是<b>纵深防御</b>：服务层已判过期（42209），这里再判一次，
 * 避免"检查后过期"的窗口。
 *
 * <h2>租户隔离</h2>
 * <p>每条 SQL 都带 {@code user_id}；不存在"只按 approvalId 操作"的入口。
 *
 * <p><b>未验证（BLOCKED）</b>：条件 UPDATE 的真实行为、ENUM 往返、
 * {@code approved_by} 外键校验——均需 MySQL 环境。
 */
public class JdbcApprovalRepository implements ApprovalRepository {

    public static final String SELECT_COLUMNS =
            "id, user_id, application_id, application_version_id, content_type, content_hash, "
                    + "version_no, status, approved_at, approved_by, consumed_at, expires_at, "
                    + "created_at";

    public static final String INSERT_SQL =
            "INSERT INTO approvals (user_id, application_id, application_version_id, content_type, "
                    + "content_hash, version_no, status, approved_at, approved_by, consumed_at, "
                    + "expires_at, created_at) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)";

    public static final String FIND_BY_ID_SQL =
            "SELECT " + SELECT_COLUMNS + " FROM approvals WHERE id = ? AND user_id = ?";

    /** 当前读：消费路径获取权威状态（E.10-C / N-2）。 */
    public static final String FIND_BY_ID_FOR_UPDATE_SQL = FIND_BY_ID_SQL + " FOR UPDATE";

    public static final String FIND_BY_USER_SQL =
            "SELECT " + SELECT_COLUMNS + " FROM approvals WHERE user_id = ? ORDER BY id DESC";

    public static final String FIND_APPROVED_BY_APP_KIND_SQL =
            "SELECT " + SELECT_COLUMNS + " FROM approvals "
                    + "WHERE user_id = ? AND application_id = ? AND content_type = ? AND status = ?";

    /** 当前读：按 (user, application, version) 精确取行（E.7-F-E 方案 A）。 */
    public static final String FIND_BY_IDENTITY_FOR_UPDATE_SQL =
            "SELECT " + SELECT_COLUMNS + " FROM approvals "
                    + "WHERE user_id = ? AND application_id = ? AND application_version_id = ? "
                    + "FOR UPDATE";

    /** 当前读：同 FIND_APPROVED_BY_APP_KIND_SQL，但绕过 RR 快照（E.7-F-E 方案 A）。 */
    public static final String FIND_APPROVED_BY_APP_KIND_FOR_UPDATE_SQL =
            FIND_APPROVED_BY_APP_KIND_SQL + " FOR UPDATE";

    public static final String CAS_CONSUME_SQL =
            "UPDATE approvals SET status = ?, consumed_at = ? "
                    + "WHERE id = ? AND user_id = ? AND status = ? AND consumed_at IS NULL "
                    + "AND (expires_at IS NULL OR expires_at > ?)";

    /** 批准临界区的行锁（父记录 applications）：同一租户申请串行化。 */
    public static final String LOCK_APPLICATION_SQL =
            "SELECT id FROM applications WHERE user_id = ? AND id = ? FOR UPDATE";

    public static final String CAS_VOID_SQL =
            "UPDATE approvals SET status = ? "
                    + "WHERE id = ? AND user_id = ? AND status = ?";

    private final JdbcTemplate jdbc;

    private final Clock clock;

    public JdbcApprovalRepository(JdbcTemplate jdbc, Clock clock) {
        this.jdbc = Objects.requireNonNull(jdbc, "jdbc 不能为 null");
        this.clock = Objects.requireNonNull(clock, "clock 不能为 null");
    }

    @Override
    public Approval insert(Approval approval) {
        Objects.requireNonNull(approval, "approval 不能为 null");
        KeyHolder keys = new GeneratedKeyHolder();
        jdbc.update(connection -> {
            PreparedStatement ps = connection.prepareStatement(INSERT_SQL, new String[] {"id"});
            ps.setLong(1, approval.userId());
            ps.setLong(2, approval.applicationId());
            ps.setLong(3, approval.applicationVersionId());
            ps.setString(4, approval.contentType().dbValue());
            ps.setString(5, approval.contentHash());
            ps.setInt(6, approval.versionNo());
            ps.setString(7, approval.status().dbValue());
            ps.setTimestamp(8, Timestamp.from(approval.approvedAt()));
            if (approval.approvedBy() == null) {
                ps.setNull(9, Types.BIGINT);
            } else {
                ps.setLong(9, approval.approvedBy());
            }
            setNullableTimestamp(ps, 10, approval.consumedAt());
            setNullableTimestamp(ps, 11, approval.expiresAt());
            ps.setTimestamp(12, Timestamp.from(approval.createdAt()));
            return ps;
        }, keys);
        long id = Objects.requireNonNull(keys.getKey(), "数据库未返回自增主键").longValue();
        return new Approval(id, approval.userId(), approval.applicationId(),
                approval.applicationVersionId(), approval.contentType(), approval.contentHash(),
                approval.versionNo(), approval.status(), approval.approvedAt(),
                approval.approvedBy(), approval.consumedAt(), approval.expiresAt(),
                approval.createdAt());
    }

    @Override
    public Optional<Approval> findByIdAndUserId(long id, long userId) {
        List<Approval> rows = jdbc.query(FIND_BY_ID_SQL, mapper(), id, userId);
        return rows.isEmpty() ? Optional.empty() : Optional.of(rows.get(0));
    }

    /**
     * 按 id 读取<b>当前读</b>（{@code FOR UPDATE}；E.10-C / N-2）。
     *
     * <p>调用前必须已持有 {@code applications} 父行锁（锁顺序 applications → approvals）。
     */
    @Override
    public Optional<Approval> findByIdAndUserIdForUpdate(long id, long userId) {
        List<Approval> rows = jdbc.query(FIND_BY_ID_FOR_UPDATE_SQL, mapper(), id, userId);
        return rows.isEmpty() ? Optional.empty() : Optional.of(rows.get(0));
    }

    @Override
    public List<Approval> findByUserId(long userId) {
        return List.copyOf(jdbc.query(FIND_BY_USER_SQL, mapper(), userId));
    }

    @Override
    public List<Approval> findApprovedByApplicationAndKind(
            long userId, long applicationId, String kind) {
        return List.copyOf(jdbc.query(FIND_APPROVED_BY_APP_KIND_SQL, mapper(),
                userId, applicationId, kind, ApprovalStatus.APPROVED.dbValue()));
    }

    @Override
    public Optional<Approval> findByIdentityForUpdate(
            long userId, long applicationId, long versionId) {
        List<Approval> rows = jdbc.query(FIND_BY_IDENTITY_FOR_UPDATE_SQL, mapper(),
                userId, applicationId, versionId);
        return rows.isEmpty() ? Optional.empty() : Optional.of(rows.get(0));
    }

    @Override
    public List<Approval> findApprovedByApplicationAndKindForUpdate(
            long userId, long applicationId, String kind) {
        return List.copyOf(jdbc.query(FIND_APPROVED_BY_APP_KIND_FOR_UPDATE_SQL, mapper(),
                userId, applicationId, kind, ApprovalStatus.APPROVED.dbValue()));
    }

    /**
     * 锁定父申请行（{@code SELECT ... FOR UPDATE}）。
     *
     * <p>必须在服务层事务内、且在读取已有审批之前调用；否则锁不覆盖判断与写入。
     * 行不存在时返回空结果（服务层已先行校验 40409，此处不重复造错）。
     */
    @Override
    public void lockApplicationForApproval(long userId, long applicationId) {
        jdbc.query(LOCK_APPLICATION_SQL, rs -> { }, userId, applicationId);
    }

    @Override
    public int compareAndConsume(
            long id, long userId, ApprovalStatus expected, Instant consumedAt) {
        return jdbc.update(CAS_CONSUME_SQL,
                ApprovalStatus.CONSUMED.dbValue(),
                Timestamp.from(consumedAt),
                id, userId, expected.dbValue(),
                Timestamp.from(clock.instant()));
    }

    @Override
    public int compareAndVoid(long id, long userId, ApprovalStatus expected) {
        return jdbc.update(CAS_VOID_SQL,
                ApprovalStatus.VOIDED.dbValue(),
                id, userId, expected.dbValue());
    }

    /**
     * JDBC 实现不提供"清空全部审批"——那是内存测试替身的便利，不是生产能力。
     *
     * @throws UnsupportedOperationException 恒抛
     */
    @Override
    public void clear() {
        throw new UnsupportedOperationException("JDBC 审批仓储不提供清空能力");
    }

    private RowMapper<Approval> mapper() {
        return (ResultSet rs, int rowNum) -> new Approval(
                rs.getLong("id"),
                rs.getLong("user_id"),
                rs.getLong("application_id"),
                rs.getLong("application_version_id"),
                ApplicationVersionKind.fromDbValue(rs.getString("content_type")),
                rs.getString("content_hash"),
                rs.getInt("version_no"),
                ApprovalStatus.fromDbValue(rs.getString("status")),
                toInstant(rs.getTimestamp("approved_at")),
                nullableLong(rs, "approved_by"),
                toInstant(rs.getTimestamp("consumed_at")),
                toInstant(rs.getTimestamp("expires_at")),
                toInstant(rs.getTimestamp("created_at")));
    }

    private static void setNullableTimestamp(PreparedStatement ps, int index, Instant value)
            throws java.sql.SQLException {
        if (value == null) {
            ps.setNull(index, Types.TIMESTAMP);
        } else {
            ps.setTimestamp(index, Timestamp.from(value));
        }
    }

    private static Long nullableLong(ResultSet rs, String column) throws java.sql.SQLException {
        long value = rs.getLong(column);
        return rs.wasNull() ? null : value;
    }

    private static Instant toInstant(Timestamp timestamp) {
        return timestamp == null ? null : timestamp.toInstant();
    }
}
