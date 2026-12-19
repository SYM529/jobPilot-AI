package com.jobpilot.ai.credential;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Clock;
import java.util.Objects;
import java.util.Optional;

import org.springframework.jdbc.core.JdbcTemplate;

/**
 * {@code user_ai_credentials}（V23）的 JDBC 适配器。
 *
 * <p>upsert 依赖唯一键 {@code uk_cred_user_provider}；不提供新密文时
 * 通过 {@code COALESCE(?, key_ciphertext)} 保留旧值，避免"改个模型名就把 key 清空"。
 */
public class JdbcAiCredentialRepository implements AiCredentialRepository {

    private static final String COLUMNS =
            "id, user_id, provider, base_url, model, key_ciphertext, key_iv, key_version, "
                    + "key_fingerprint, key_hint, status, last_verified_at, created_at, updated_at";

    private static final String UPSERT_SQL =
            "INSERT INTO user_ai_credentials (user_id, provider, base_url, model, "
                    + "key_ciphertext, key_iv, key_version, key_fingerprint, key_hint, "
                    + "status, created_at, updated_at) "
                    + "VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, 'active', ?, ?) "
                    + "ON DUPLICATE KEY UPDATE base_url = VALUES(base_url), model = VALUES(model), "
                    + "key_ciphertext = VALUES(key_ciphertext), "
                    + "key_iv = VALUES(key_iv), "
                    + "key_version = VALUES(key_version), "
                    + "key_fingerprint = VALUES(key_fingerprint), "
                    + "key_hint = VALUES(key_hint), "
                    + "status = 'active', updated_at = VALUES(updated_at)";

    private static final String SELECT_SQL =
            "SELECT " + COLUMNS + " FROM user_ai_credentials WHERE user_id = ? AND provider = ?";

    private static final String DELETE_SQL =
            "DELETE FROM user_ai_credentials WHERE user_id = ? AND provider = ?";

    private static final String MARK_SQL =
            "UPDATE user_ai_credentials SET status = ?, last_verified_at = ? "
                    + "WHERE user_id = ? AND provider = ?";

    private final JdbcTemplate jdbcTemplate;

    private final Clock clock;

    public JdbcAiCredentialRepository(JdbcTemplate jdbcTemplate, Clock clock) {
        this.jdbcTemplate = Objects.requireNonNull(jdbcTemplate, "jdbcTemplate 不能为 null");
        this.clock = Objects.requireNonNull(clock, "clock 不能为 null");
    }

    @Override
    public UserAiCredential save(SecretDraft draft) {
        Objects.requireNonNull(draft, "draft 不能为 null");
        SecretDraft effective = draft;
        if (!draft.hasNewSecret()) {
            // 沿用旧密文（只改 model/baseUrl）：在 Java 层补全，避免依赖
            // MySQL 对 `VALUES(col)` + 裸列名的 COALESCE 语义（8.4 下对 NULL 有歧义）。
            UserAiCredential previous = findByUserIdAndProvider(draft.userId(), draft.provider())
                    .orElseThrow(() -> new IllegalStateException("首次保存必须提供密钥"));
            UserAiCredential.SecretMaterial material = previous.withSecretAccess();
            effective = new SecretDraft(
                    draft.userId(), draft.provider(), draft.baseUrl(), draft.model(),
                    material.ciphertext(), material.iv(), material.keyVersion(),
                    previous.keyFingerprint(), previous.keyHint(),
                    draft.now() == null ? clock.instant() : draft.now());
        }
        Timestamp now = Timestamp.from(
                effective.now() == null ? clock.instant() : effective.now());
        jdbcTemplate.update(UPSERT_SQL,
                effective.userId(), effective.provider(),
                effective.baseUrl(), effective.model(),
                effective.keyCiphertext(), effective.keyIv(), effective.keyVersion(),
                effective.keyFingerprint(), effective.keyHint(), now, now);
        return findByUserIdAndProvider(effective.userId(), effective.provider())
                .orElseThrow(() -> new IllegalStateException("凭据写入后无法回读"));
    }

    @Override
    public Optional<UserAiCredential> findByUserIdAndProvider(long userId, String provider) {
        return jdbcTemplate.query(SELECT_SQL, this::map, userId, provider).stream().findFirst();
    }

    @Override
    public boolean delete(long userId, String provider) {
        return jdbcTemplate.update(DELETE_SQL, userId, provider) == 1;
    }

    @Override
    public void markVerification(long userId, String provider, boolean success, java.time.Instant now) {
        jdbcTemplate.update(MARK_SQL, success ? "active" : "invalid",
                Timestamp.from(now), userId, provider);
    }

    private UserAiCredential map(ResultSet rs, int rowNum) throws SQLException {
        return new UserAiCredential(
                rs.getLong("id"),
                rs.getLong("user_id"),
                rs.getString("provider"),
                rs.getString("base_url"),
                rs.getString("model"),
                rs.getBytes("key_ciphertext"),
                rs.getBytes("key_iv"),
                rs.getString("key_version"),
                rs.getString("key_fingerprint"),
                rs.getString("key_hint"),
                rs.getString("status"),
                instant(rs, "last_verified_at"),
                instant(rs, "created_at"),
                instant(rs, "updated_at"));
    }

    private static java.time.Instant instant(ResultSet rs, String column) throws SQLException {
        Timestamp value = rs.getTimestamp(column);
        return value == null ? null : value.toInstant();
    }
}
