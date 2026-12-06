package com.jobpilot.auth.session;

import java.time.Instant;
import java.util.Objects;

/**
 * refresh token family（V20 {@code refresh_families}）。
 *
 * <p>{@code rotationKeyHash} 为 {@code SHA-256(rotationKey)} 的 64 位小写 hex；
 * 迁移前历史 family 为 {@code null}（无幂等能力）。明文 rotationKey 不落库。
 */
public record RefreshFamily(
        String familyId,
        long userId,
        String rotationKeyHash,
        Instant createdAt,
        Instant revokedAt) {

    public RefreshFamily {
        Objects.requireNonNull(familyId, "familyId 不能为 null");
        if (userId <= 0) {
            throw new IllegalArgumentException("userId 必须为正整数");
        }
        Objects.requireNonNull(createdAt, "createdAt 不能为 null");
    }

    /** family 是否已被整体撤销（撤销后幂等回放一律失效）。 */
    public boolean isRevoked() {
        return revokedAt != null;
    }
}
