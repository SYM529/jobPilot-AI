package com.jobpilot.auth.session;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.Objects;
import java.util.Optional;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.jdbc.support.KeyHolder;
import org.springframework.stereotype.Repository;

/**
 * {@link SessionRepository} 的 JDBC 生产实现（E.2-C2-b）。
 *
 * <p><b>SQL 来源</b>：每条语句逐条对应 ADR-002 §5（轮换）、§7（撤销）、§3/§4（生命周期与
 * 数据库时间基准）。<b>不新增列、不改 WHERE 语义</b>——例如消费语句的四条件
 * （hash + 未撤销 + 未过期 + family 未到期）与 ADR-002 §5 ④ 逐项一致，删掉任何一条
 * 都会破坏"原子消费"的重放防护。
 *
 * <p><b>这是生产持久化实现</b>，要求真实 MySQL 与 {@code user_sessions} 表
 * （迁移 SQL {@code V2__create_user_sessions.sql}，本阶段只交付不执行）。
 * 行锁 / affected_rows / 唯一键等语义<b>只有真实数据库才有</b>，内存替身测不出
 * 并发问题（ADR-002 §11），因此并发验收明确标 BLOCKED。
 */
@Repository
public class JdbcSessionRepository implements SessionRepository {

    /**
     * 锁定读列集：业务判定列 + 撤销痕迹列 + db_now（判定基准，ADR-002 §4）。
     *
     * <p><b>必须与 {@link #mapLocked} 读取的列名逐一对应</b>。E.7-F-D 修复：
     * 原清单漏了 {@code refresh_token_hash}，而 {@code mapLocked} 要用它构造
     * {@link UserSession}，真实结果集上会抛 {@code Column 'refresh_token_hash' not found}
     * （只有真实 ResultSet 才暴露，替身测试测不出）。该列是 refresh 令牌的 SHA-256 摘要，
     * 不是明文令牌，读入内存对象不引入新的泄露面（明文只在请求中出现，从不落库）。
     */
    private static final String LOCK_COLUMNS =
            "id, user_id, family_id, refresh_token_hash, token_version, family_expires_at, "
                    + "issued_at, expires_at, last_used_at, rotated_from_id, device_label, "
                    + "user_agent_hash, ip_hash, revoked_at, revoke_reason, created_at, "
                    + "NOW(3) AS db_now";

    private final JdbcTemplate jdbc;

    public JdbcSessionRepository(JdbcTemplate jdbc) {
        this.jdbc = Objects.requireNonNull(jdbc, "jdbc 不能为 null");
    }

    // ------------------------------------------------------------------
    // 轮换协议（ADR-002 §5）
    // ------------------------------------------------------------------

    @Override
    public Optional<UserSession.Locked> lockByTokenHash(String refreshTokenHash) {
        requireHash(refreshTokenHash);
        List<UserSession.Locked> rows = jdbc.query(
                "SELECT " + LOCK_COLUMNS + " FROM user_sessions "
                        + "WHERE refresh_token_hash = ? FOR UPDATE",
                JdbcSessionRepository::mapLocked,
                refreshTokenHash);
        return rows.isEmpty() ? Optional.empty() : Optional.of(rows.get(0));
    }

    @Override
    public int consumeByTokenHash(String refreshTokenHash) {
        requireHash(refreshTokenHash);
        // ADR-002 §5 ④ 原文四条件，逐项保留：
        return jdbc.update(
                "UPDATE user_sessions "
                        + "SET revoked_at = NOW(3), revoke_reason = 'rotated', last_used_at = NOW(3) "
                        + "WHERE refresh_token_hash = ? "
                        + "  AND revoked_at IS NULL "
                        + "  AND expires_at > NOW(3) "
                        + "  AND family_expires_at > NOW(3)",
                refreshTokenHash);
    }

    @Override
    public long insertRotation(
            long userId, String familyId, String refreshTokenHash,
            int nextTokenVersion, long rotatedFromId, Instant inheritedFamilyExpiresAt) {
        requireHash(refreshTokenHash);
        Objects.requireNonNull(inheritedFamilyExpiresAt, "inheritedFamilyExpiresAt 不能为 null");
        // expires_at 由 SQL 计算：MIN(NOW(3)+30d, family 绝对上限)（ADR-002 §3/§5 ⑥）
        KeyHolder keyHolder = new GeneratedKeyHolder();
        jdbc.update(con -> {
            var ps = con.prepareStatement(
                    "INSERT INTO user_sessions "
                            + "(user_id, family_id, refresh_token_hash, token_version, "
                            + " family_expires_at, issued_at, expires_at, rotated_from_id, created_at) "
                            + "VALUES (?, ?, ?, ?, ?, NOW(3), LEAST(DATE_ADD(NOW(3), INTERVAL 30 DAY), ?), ?, NOW(3))",
                    java.sql.Statement.RETURN_GENERATED_KEYS);
            ps.setLong(1, userId);
            ps.setString(2, familyId);
            ps.setString(3, refreshTokenHash);
            ps.setInt(4, nextTokenVersion);
            ps.setTimestamp(5, Timestamp.from(inheritedFamilyExpiresAt));
            ps.setTimestamp(6, Timestamp.from(inheritedFamilyExpiresAt));
            ps.setLong(7, rotatedFromId);
            return ps;
        }, keyHolder);
        return requireKey(keyHolder, "user_sessions 轮换插入");
    }

    @Override
    public long insertInitialSession(long userId, String familyId, String refreshTokenHash) {
        requireHash(refreshTokenHash);
        KeyHolder keyHolder = new GeneratedKeyHolder();
        jdbc.update(con -> {
            var ps = con.prepareStatement(
                    "INSERT INTO user_sessions "
                            + "(user_id, family_id, refresh_token_hash, token_version, "
                            + " family_expires_at, issued_at, expires_at, created_at) "
                            + "VALUES (?, ?, ?, 0, DATE_ADD(NOW(3), INTERVAL 90 DAY), "
                            + "NOW(3), DATE_ADD(NOW(3), INTERVAL 30 DAY), NOW(3))",
                    java.sql.Statement.RETURN_GENERATED_KEYS);
            ps.setLong(1, userId);
            ps.setString(2, familyId);
            ps.setString(3, refreshTokenHash);
            return ps;
        }, keyHolder);
        return requireKey(keyHolder, "user_sessions 初始插入");
    }

    // ------------------------------------------------------------------
    // 撤销（ADR-002 §7；全部带 userId，禁止跨用户）
    // ------------------------------------------------------------------

    @Override
    public int revokeFamily(long userId, String familyId, String reason) {
        Objects.requireNonNull(reason, "reason 不能为 null");
        return jdbc.update(
                "UPDATE user_sessions SET revoked_at = NOW(3), revoke_reason = ? "
                        + "WHERE user_id = ? AND family_id = ? AND revoked_at IS NULL",
                reason, userId, familyId);
    }

    @Override
    public int revokeById(long userId, long sessionId, String reason) {
        Objects.requireNonNull(reason, "reason 不能为 null");
        return jdbc.update(
                "UPDATE user_sessions SET revoked_at = NOW(3), revoke_reason = ? "
                        + "WHERE id = ? AND user_id = ? AND revoked_at IS NULL",
                reason, sessionId, userId);
    }

    @Override
    public int revokeAllForUser(long userId, String reason) {
        Objects.requireNonNull(reason, "reason 不能为 null");
        return jdbc.update(
                "UPDATE user_sessions SET revoked_at = NOW(3), revoke_reason = ? "
                        + "WHERE user_id = ? AND revoked_at IS NULL",
                reason, userId);
    }

    // ------------------------------------------------------------------
    // E.22-A-R3e：V20 family 与幂等流水
    // ------------------------------------------------------------------

    @Override
    public void insertFamily(long userId, String familyId, String rotationKeyHash) {
        Objects.requireNonNull(familyId, "familyId 不能为 null");
        requireOptionalHash(rotationKeyHash, "rotationKeyHash");
        jdbc.update(
                "INSERT INTO refresh_families "
                        + "(family_id, user_id, rotation_key_hash, created_at, revoked_at) "
                        + "VALUES (?, ?, ?, NOW(3), NULL)",
                familyId, userId, rotationKeyHash);
    }

    @Override
    public Optional<RefreshFamily> findFamily(String familyId) {
        Objects.requireNonNull(familyId, "familyId 不能为 null");
        List<RefreshFamily> rows = jdbc.query(
                "SELECT family_id, user_id, rotation_key_hash, created_at, revoked_at "
                        + "FROM refresh_families WHERE family_id = ?",
                (rs, rowNum) -> new RefreshFamily(
                        rs.getString("family_id"),
                        rs.getLong("user_id"),
                        rs.getString("rotation_key_hash"),
                        toInstant(rs.getTimestamp("created_at"), "created_at"),
                        toInstant(rs.getTimestamp("revoked_at"), "revoked_at")),
                familyId);
        return rows.isEmpty() ? Optional.empty() : Optional.of(rows.get(0));
    }

    @Override
    public void insertJournal(NewRotationJournalEntry entry) {
        requireHash(entry.oldTokenHash());
        requireHash(entry.rotationKeyHash());
        int rows = jdbc.update(
                "INSERT INTO refresh_rotation_journal "
                        + "(user_id, family_id, old_token_hash, rotation_key_hash, new_session_id, "
                        + " successor_iv, successor_ct, key_version, created_at, expires_at) "
                        + "SELECT ?, ?, ?, ?, ?, ?, ?, ?, revoked_at, "
                        + "       DATE_ADD(revoked_at, INTERVAL 10 SECOND) "
                        + "FROM user_sessions WHERE id = ? AND user_id = ? AND family_id = ?",
                entry.userId(), entry.familyId(), entry.oldTokenHash(), entry.rotationKeyHash(),
                entry.newSessionId(), entry.successorIv(), entry.successorCt(), entry.keyVersion(),
                entry.rotatedFromId(), entry.userId(), entry.familyId());
        if (rows != 1) {
            // 旧行不存在/不属于该 user+family：协议外状态，整体回滚
            throw new IllegalStateException("rotation journal insert affected " + rows);
        }
    }

    @Override
    public Optional<RotationJournalEntry> findJournalForReplay(
            String oldTokenHash, String rotationKeyHash) {
        requireHash(oldTokenHash);
        requireHash(rotationKeyHash);
        List<RotationJournalEntry> rows = jdbc.query(
                "SELECT id, user_id, family_id, old_token_hash, rotation_key_hash, new_session_id, "
                        + "successor_iv, successor_ct, key_version, created_at, expires_at "
                        + "FROM refresh_rotation_journal "
                        + "WHERE old_token_hash = ? AND rotation_key_hash = ? "
                        + "  AND expires_at >= NOW(3) FOR SHARE",
                (rs, rowNum) -> new RotationJournalEntry(
                        rs.getLong("id"),
                        rs.getLong("user_id"),
                        rs.getString("family_id"),
                        rs.getString("old_token_hash"),
                        rs.getString("rotation_key_hash"),
                        rs.getLong("new_session_id"),
                        rs.getBytes("successor_iv"),
                        rs.getBytes("successor_ct"),
                        rs.getString("key_version"),
                        toInstant(rs.getTimestamp("created_at"), "created_at"),
                        toInstant(rs.getTimestamp("expires_at"), "expires_at")),
                oldTokenHash, rotationKeyHash);
        return rows.isEmpty() ? Optional.empty() : Optional.of(rows.get(0));
    }

    @Override
    public Optional<Integer> findTokenVersion(long sessionId) {
        List<Integer> rows = jdbc.query(
                "SELECT token_version FROM user_sessions WHERE id = ?",
                (rs, rowNum) -> rs.getInt(1),
                sessionId);
        return rows.isEmpty() ? Optional.empty() : Optional.of(rows.get(0));
    }

    @Override
    public int deleteExpiredJournal() {
        return jdbc.update(
                "DELETE FROM refresh_rotation_journal WHERE expires_at < NOW(3) LIMIT 200");
    }

    // ------------------------------------------------------------------

    private static void requireOptionalHash(String value, String name) {
        if (value != null && value.length() != RefreshTokens.HASH_LENGTH) {
            throw new IllegalArgumentException(
                    name + " 必须为 " + RefreshTokens.HASH_LENGTH + " 字符的 SHA-256 hex 或 null");
        }
    }

    private static long requireKey(KeyHolder keyHolder, String what) {
        Number key = keyHolder.getKey();
        if (key == null) {
            throw new IllegalStateException(what + "后未取回自增主键");
        }
        return key.longValue();
    }

    private static void requireHash(String refreshTokenHash) {
        Objects.requireNonNull(refreshTokenHash, "refreshTokenHash 不能为 null");
        if (refreshTokenHash.length() != RefreshTokens.HASH_LENGTH) {
            throw new IllegalArgumentException(
                    "refreshTokenHash 必须是 " + RefreshTokens.HASH_LENGTH + " 字符的 SHA-256 hex");
        }
    }

    private static UserSession.Locked mapLocked(ResultSet rs, int rowNum) throws SQLException {
        UserSession session = new UserSession(
                rs.getLong("id"),
                rs.getLong("user_id"),
                rs.getString("family_id"),
                rs.getString("refresh_token_hash"),
                rs.getInt("token_version"),
                toInstant(rs.getTimestamp("family_expires_at"), "family_expires_at"),
                toInstant(rs.getTimestamp("issued_at"), "issued_at"),
                toInstant(rs.getTimestamp("expires_at"), "expires_at"),
                toInstant(rs.getTimestamp("last_used_at"), "last_used_at"),
                rs.getObject("rotated_from_id") == null ? null : rs.getLong("rotated_from_id"),
                rs.getString("device_label"),
                rs.getString("user_agent_hash"),
                rs.getString("ip_hash"),
                toInstant(rs.getTimestamp("revoked_at"), "revoked_at"),
                rs.getString("revoke_reason"),
                toInstant(rs.getTimestamp("created_at"), "created_at"));
        Instant dbNow = toInstant(rs.getTimestamp("db_now"), "db_now");
        return new UserSession.Locked(session, dbNow);
    }

    private static Instant toInstant(Timestamp timestamp, String column) {
        return timestamp == null ? null : timestamp.toInstant();
    }
}
