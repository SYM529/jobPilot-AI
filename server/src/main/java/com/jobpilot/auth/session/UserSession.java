package com.jobpilot.auth.session;

import java.time.Instant;
import java.util.Objects;

/**
 * 用户会话行（E.2-C2-b，对应 {@code user_sessions}，结构逐列对应 ADR-002 §2）。
 *
 * <p><b>字段边界</b>：本记录只含<b>库中已有</b>的列；{@code refresh_token_hash} 是
 * SHA-256 hex——<b>明文 refresh token 不存在任何领域对象里</b>，只在生成瞬间于内存中
 * 流向 HTTP 层（写 cookie）。
 *
 * <p><b>语义（ADR-002 §3）</b>：
 * <ul>
 *   <li>{@code expiresAt}：单令牌滑动过期（30d）；</li>
 *   <li>{@code familyExpiresAt}：family 绝对上限（90d），轮换时原样继承；</li>
 *   <li>{@code tokenVersion}：family 内单调递增，由 {@code uk_session_version} 强制唯一；</li>
 *   <li>{@code revokedAt}/{@code revokeReason}：撤销痕迹；自然过期的行两者均为 NULL。</li>
 * </ul>
 */
public record UserSession(
        long id,
        long userId,
        String familyId,
        String refreshTokenHash,
        int tokenVersion,
        Instant familyExpiresAt,
        Instant issuedAt,
        Instant expiresAt,
        Instant lastUsedAt,
        Long rotatedFromId,
        String deviceLabel,
        String userAgentHash,
        String ipHash,
        Instant revokedAt,
        String revokeReason,
        Instant createdAt) {

    public UserSession {
        if (id <= 0) {
            throw new IllegalArgumentException("会话 id 必须为正整数");
        }
        if (userId <= 0) {
            throw new IllegalArgumentException("userId 必须为正整数");
        }
        Objects.requireNonNull(familyId, "familyId 不能为 null");
        if (familyId.isBlank()) {
            throw new IllegalArgumentException("familyId 不能为空白");
        }
        Objects.requireNonNull(refreshTokenHash, "refreshTokenHash 不能为 null");
        if (refreshTokenHash.length() != RefreshTokens.HASH_LENGTH) {
            throw new IllegalArgumentException(
                    "refreshTokenHash 必须是 " + RefreshTokens.HASH_LENGTH + " 字符的 SHA-256 hex");
        }
        if (tokenVersion < 0) {
            throw new IllegalArgumentException("tokenVersion 不得为负");
        }
        Objects.requireNonNull(familyExpiresAt, "familyExpiresAt 不能为 null");
        Objects.requireNonNull(issuedAt, "issuedAt 不能为 null");
        Objects.requireNonNull(expiresAt, "expiresAt 不能为 null");
        Objects.requireNonNull(createdAt, "createdAt 不能为 null");
    }

    /** 是否已被撤销（自然过期不算撤销）。 */
    public boolean isRevoked() {
        return revokedAt != null;
    }

    /** 日志安全表示：只含 id/user/family/version 与撤销状态，不含任何令牌材料。 */
    @Override
    public String toString() {
        return "UserSession{id=" + id + ", userId=" + userId + ", family=" + familyId
                + ", tokenVersion=" + tokenVersion + ", revoked=" + isRevoked()
                + ", revokeReason=" + revokeReason + "}";
    }

    /** 锁定读的返回：会话行 + 数据库时钟（ADR-002 §4：判定一律以 {@code db_now} 为准）。 */
    public record Locked(UserSession session, Instant dbNow) {

        public Locked {
            Objects.requireNonNull(session, "session 不能为 null");
            Objects.requireNonNull(dbNow, "dbNow 不能为 null");
        }
    }
}
