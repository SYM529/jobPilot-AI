package com.jobpilot.user.repository;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.Objects;
import java.util.Optional;

import org.springframework.dao.EmptyResultDataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.jdbc.support.KeyHolder;
import org.springframework.stereotype.Repository;

import com.jobpilot.user.domain.User;
import com.jobpilot.user.domain.UserStatus;

/**
 * {@link UserRepository} 的 JDBC 生产实现（E.2-C2-b）。
 *
 * <p><b>这是生产持久化实现</b>，不是内存替身；它要求真实 MySQL（8.0.16+）与
 * {@code users} 表（迁移 SQL：{@code db/migration/V1__create_users.sql}，本阶段只交付不执行）。
 *
 * <p><b>约定来源</b>：
 * <ul>
 *   <li>列定义：{@code phase-d-ddl-spec.md} §3.1 + E.2-B1 裁决（Q-B Argon2id、Q-03 status 取值）；</li>
 *   <li>时间：列是 {@code DATETIME}（G-T4），库时区 UTC（G-T5），{@code created_at} 由
 *       SQL {@code NOW()} 写入（数据库时钟），不由应用传入；</li>
 *   <li>状态：经 {@link UserStatus#fromDbValue} 严格映射——<b>未知数据库取值直接抛异常，
 *       不静默转换</b>（提示词 §三.1 要求）；</li>
 *   <li>无 {@code updated_at}（Q-02 待决，不擅自加列），更新语句不写时间戳。</li>
 * </ul>
 *
 * <p><b>隔离边界</b>：本表是用户根表，所有查询都以本用户的主键/唯一键为条件；
 * {@code email} 唯一键由数据库强制，唯一冲突以 {@code DuplicateKeyException} 冒泡给服务层
 * （映射 409 是服务层职责，仓储不做业务翻译）。
 */
@Repository
public class JdbcUserRepository implements UserRepository {

    private static final String SELECT_COLUMNS =
            "id, email, display_name, status, created_at, deleted_at";

    private static final RowMapper<User> USER_MAPPER = JdbcUserRepository::mapUser;

    private final JdbcTemplate jdbc;

    public JdbcUserRepository(JdbcTemplate jdbc) {
        this.jdbc = Objects.requireNonNull(jdbc, "jdbc 不能为 null");
    }

    @Override
    public Optional<User> findById(long id) {
        List<User> rows = jdbc.query(
                "SELECT " + SELECT_COLUMNS + " FROM users WHERE id = ?",
                USER_MAPPER, id);
        return rows.isEmpty() ? Optional.empty() : Optional.of(rows.get(0));
    }

    @Override
    public Optional<User> findByEmail(String normalizedEmail) {
        requireNormalized(normalizedEmail);
        List<User> rows = jdbc.query(
                "SELECT " + SELECT_COLUMNS + " FROM users WHERE email = ?",
                USER_MAPPER, normalizedEmail);
        return rows.isEmpty() ? Optional.empty() : Optional.of(rows.get(0));
    }

    @Override
    public Optional<String> findPasswordHashByEmail(String normalizedEmail) {
        requireNormalized(normalizedEmail);
        try {
            String hash = jdbc.queryForObject(
                    "SELECT password_hash FROM users WHERE email = ?",
                    String.class, normalizedEmail);
            return Optional.ofNullable(hash);
        } catch (EmptyResultDataAccessException ex) {
            return Optional.empty();
        }
    }

    @Override
    public User insert(String normalizedEmail, String displayName, String passwordHash) {
        requireNormalized(normalizedEmail);
        Objects.requireNonNull(passwordHash, "passwordHash 不能为 null");
        Objects.requireNonNull(displayName, "displayName 不能为 null");

        // created_at 由数据库时钟写入（NOW()，服务器 UTC）；status 固定 active（注册即启用，
        // 无邮箱验证流程——ADR-004 非目标）。不做 email 大小写改写：调用方必须传规范化值。
        KeyHolder keyHolder = new GeneratedKeyHolder();
        jdbc.update(con -> {
            var ps = con.prepareStatement(
                    "INSERT INTO users (email, password_hash, display_name, status, created_at) "
                            + "VALUES (?, ?, ?, 'active', NOW())",
                    java.sql.Statement.RETURN_GENERATED_KEYS);
            ps.setString(1, normalizedEmail);
            ps.setString(2, passwordHash);
            ps.setString(3, displayName);
            return ps;
        }, keyHolder);

        Number key = keyHolder.getKey();
        if (key == null) {
            throw new IllegalStateException("users 插入后未取回自增主键");
        }
        return findById(key.longValue())
                .orElseThrow(() -> new IllegalStateException("users 插入后回读失败：id=" + key));
    }

    @Override
    public boolean updateDisplayName(long id, String displayName) {
        Objects.requireNonNull(displayName, "displayName 不能为 null");
        return jdbc.update(
                "UPDATE users SET display_name = ? WHERE id = ?",
                displayName, id) == 1;
    }

    @Override
    public boolean updatePasswordHash(long id, String newPasswordHash) {
        Objects.requireNonNull(newPasswordHash, "newPasswordHash 不能为 null");
        return jdbc.update(
                "UPDATE users SET password_hash = ? WHERE id = ?",
                newPasswordHash, id) == 1;
    }

    /** 防御：仓储层不二次归一，但拒绝"看起来没归一"的值会被误判，因此只拒绝空白/null。 */
    private static void requireNormalized(String normalizedEmail) {
        Objects.requireNonNull(normalizedEmail, "normalizedEmail 不能为 null");
        if (normalizedEmail.isBlank()) {
            throw new IllegalArgumentException("normalizedEmail 不能为空白");
        }
    }

    /**
     * 行映射（E.2-C2-b）。
     *
     * <p><b>包级可见</b>（E.7-F-D）：供同包测试用真实 {@link ResultSet} 做"独立映射测试"，
     * 从而无需向数据库写入非法 {@code status} 来触发映射分支（{@code chk_users_status}
     * 已让"写入脏值"这条路走不通）。可见性变化不改变任何运行时行为。
     */
    static User mapUser(ResultSet rs, int rowNum) throws SQLException {
        long id = rs.getLong("id");
        String email = rs.getString("email");
        String displayName = rs.getString("display_name");
        // 未知取值（脏数据 / 枚举漂移）在此抛异常：宁可失败也不静默转换成某个默认状态
        UserStatus status = UserStatus.fromDbValue(rs.getString("status"));
        Instant createdAt = toInstant(rs.getTimestamp("created_at"), "created_at");
        Instant deletedAt = toInstant(rs.getTimestamp("deleted_at"), "deleted_at");
        return new User(id, email, displayName, status, createdAt, deletedAt);
    }

    private static Instant toInstant(Timestamp timestamp, String column) {
        return timestamp == null ? null : timestamp.toInstant();
    }
}
