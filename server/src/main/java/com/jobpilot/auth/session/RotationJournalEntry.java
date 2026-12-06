package com.jobpilot.auth.session;

import java.time.Instant;
import java.util.Objects;

/**
 * 一次逻辑轮换的幂等流水（V20 {@code refresh_rotation_journal}）。
 *
 * <p>{@code successorIv}/{@code successorCt} 是后继 refresh token 的 AES-256-GCM 密文
 * （{@code ciphertext ‖ tag}），明文只在 10 秒窗口内可被解密回放。
 */
public record RotationJournalEntry(
        long id,
        long userId,
        String familyId,
        String oldTokenHash,
        String rotationKeyHash,
        long newSessionId,
        byte[] successorIv,
        byte[] successorCt,
        String keyVersion,
        Instant createdAt,
        Instant expiresAt) {

    public RotationJournalEntry {
        Objects.requireNonNull(familyId, "familyId 不能为 null");
        Objects.requireNonNull(oldTokenHash, "oldTokenHash 不能为 null");
        Objects.requireNonNull(rotationKeyHash, "rotationKeyHash 不能为 null");
        Objects.requireNonNull(successorIv, "successorIv 不能为 null");
        Objects.requireNonNull(successorCt, "successorCt 不能为 null");
        Objects.requireNonNull(keyVersion, "keyVersion 不能为 null");
        Objects.requireNonNull(createdAt, "createdAt 不能为 null");
        Objects.requireNonNull(expiresAt, "expiresAt 不能为 null");
    }

    @Override
    public String toString() {
        // 密文与令牌材料不进日志
        return "RotationJournalEntry{id=" + id + ", userId=" + userId
                + ", family=" + familyId + ", newSessionId=" + newSessionId
                + ", keyVersion=" + keyVersion + ", expiresAt=" + expiresAt
                + ", successor=<withheld>}";
    }
}
