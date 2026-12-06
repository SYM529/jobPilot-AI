package com.jobpilot.user.repository;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.Objects;
import java.util.Optional;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.stereotype.Repository;

import com.jobpilot.user.domain.UserProfile;
import com.jobpilot.user.domain.UserProfileDraft;

import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.ObjectMapper;

/**
 * {@link UserProfileRepository} 的 JDBC 生产实现（E.2-C4 领域准备；E.2-D2 改原子 upsert）。
 *
 * <p><b>契约状态</b>：E.2-D1 七项裁决（U-1~U-7）已由用户正式批准（CONFIRMED），
 * 本实现是其 U-2（upsert）/U-6（字符串数组）/U-7（空呈现 null）的持久化落点。
 *
 * <p><b>并发安全（E.2-D2 §五重点）</b>：写路径是单条
 * {@code INSERT ... ON DUPLICATE KEY UPDATE}——
 * <ul>
 *   <li>不存在 → INSERT 分支（{@code created_at} 由数据库时钟写入）；</li>
 *   <li>已存在 → UPDATE 分支，且<b>仅</b>由 {@code uk_profiles_user(user_id)} 唯一键命中
 *       本 userId 自己的行（表上只有这一个唯一键，不存在"误更新他人"的可能）；</li>
 *   <li>两个并发首写：MySQL 对同一唯一键的行级锁保证一先一后，
 *       后者自然落在 UPDATE 分支——<b>无竞态、无 DuplicateKeyException、无 500</b>；</li>
 *   <li>不依赖应用层"先查后写"判定存在性。</li>
 * </ul>
 *
 * <p><b>updated_at</b>：表无该列（Q-02 全局待决，G-T01/G-T03），
 * ODKU 的 UPDATE 分支因此只写内容列，{@code created_at} 不被触碰。
 *
 * <p><b>返回值</b>：upsert 后回读（ODKU 不返回行；GeneratedKeyHolder 在 UPDATE 分支也不可靠），
 * 保证调用方拿到的是<b>实际持久化</b>的状态。
 */
@Repository
public class JdbcUserProfileRepository implements UserProfileRepository {

    private static final String SELECT_COLUMNS =
            "id, user_id, headline, summary, location, target_roles, workplace_prefs, created_at";

    /**
     * 原子 upsert（对应 DDL-spec §3.2 / V3 迁移）。
     * UPDATE 分支只列内容列——created_at（INSERT 时写）与 id/user_id 不可被 upsert 改写。
     * {@code VALUES()} 在 MySQL 8.0.20+ 标记 deprecated 但功能保留（DatabaseVersionGuard
     * 要求 ≥8.0.16），为兼容性选择该写法；别名语法（AS new）需 ≥8.0.19。
     */
    private static final String UPSERT_SQL = """
            INSERT INTO user_profiles
              (user_id, headline, summary, location, target_roles, workplace_prefs, created_at)
            VALUES (?, ?, ?, ?, ?, ?, NOW())
            ON DUPLICATE KEY UPDATE
              headline = VALUES(headline),
              summary = VALUES(summary),
              location = VALUES(location),
              target_roles = VALUES(target_roles),
              workplace_prefs = VALUES(workplace_prefs)
            """;

    private static final TypeReference<List<String>> STRING_LIST = new TypeReference<>() {
    };

    private final JdbcTemplate jdbc;

    private final ObjectMapper objectMapper;

    /** 实例级行映射：JSON 反序列化需要 {@link ObjectMapper}（静态方法拿不到实例依赖）。 */
    private final RowMapper<UserProfile> profileMapper = this::mapProfile;

    public JdbcUserProfileRepository(JdbcTemplate jdbc, ObjectMapper objectMapper) {
        this.jdbc = Objects.requireNonNull(jdbc, "jdbc 不能为 null");
        this.objectMapper = Objects.requireNonNull(objectMapper, "objectMapper 不能为 null");
    }

    @Override
    public Optional<UserProfile> findByUserId(long userId) {
        requirePositive(userId);
        List<UserProfile> rows = jdbc.query(
                "SELECT " + SELECT_COLUMNS + " FROM user_profiles WHERE user_id = ?",
                profileMapper, userId);
        return rows.isEmpty() ? Optional.empty() : Optional.of(rows.get(0));
    }

    @Override
    public UserProfile upsert(long userId, UserProfileDraft draft) {
        requirePositive(userId);
        // 单条原子语句：INSERT 与 UPDATE 的选择由数据库完成，应用层不做存在性判定
        jdbc.update(UPSERT_SQL,
                userId,
                draft.headline(),
                draft.summary(),
                draft.location(),
                toJson(draft.targetRoles()),
                toJson(draft.workplacePrefs()));
        // 回读：返回数据库写入的真实状态（含 id 与 created_at），绝不返回未持久化的修改
        return findByUserId(userId)
                .orElseThrow(() -> new IllegalStateException("user_profiles upsert 后回读失败：userId=" + userId));
    }

    // ------------------------------------------------------------------

    private static void requirePositive(long userId) {
        if (userId <= 0) {
            throw new IllegalArgumentException("userId 必须为正整数");
        }
    }

    private String toJson(List<String> values) {
        if (values == null) {
            return null;
        }
        return objectMapper.writeValueAsString(values);
    }

    private List<String> fromJson(String json) {
        if (json == null) {
            return null;
        }
        return objectMapper.readValue(json, STRING_LIST);
    }

    private UserProfile mapProfile(ResultSet rs, int rowNum) throws SQLException {
        return new UserProfile(
                rs.getLong("id"),
                rs.getLong("user_id"),
                rs.getString("headline"),
                rs.getString("summary"),
                rs.getString("location"),
                fromJson(rs.getString("target_roles")),
                fromJson(rs.getString("workplace_prefs")),
                toInstant(rs.getTimestamp("created_at"), "created_at"));
    }

    private static Instant toInstant(Timestamp timestamp, String column) {
        return timestamp == null ? null : timestamp.toInstant();
    }
}
