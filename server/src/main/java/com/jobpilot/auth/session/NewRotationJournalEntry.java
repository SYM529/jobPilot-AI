package com.jobpilot.auth.session;

import java.util.Objects;

/**
 * 待写入的幂等流水（时间列由数据库计算：{@code created_at=NOW(3)}，
 * {@code expires_at=revoked_at+10s}）。
 *
 * @param rotatedFromId 被消费的旧 session id（用于从该行读取 {@code revoked_at}）
 * @param newSessionId  同一事务内插入的后继 session id
 */
public record NewRotationJournalEntry(
        long userId,
        String familyId,
        String oldTokenHash,
        String rotationKeyHash,
        long rotatedFromId,
        long newSessionId,
        byte[] successorIv,
        byte[] successorCt,
        String keyVersion) {

    public NewRotationJournalEntry {
        Objects.requireNonNull(familyId, "familyId 不能为 null");
        Objects.requireNonNull(oldTokenHash, "oldTokenHash 不能为 null");
        Objects.requireNonNull(rotationKeyHash, "rotationKeyHash 不能为 null");
        Objects.requireNonNull(successorIv, "successorIv 不能为 null");
        Objects.requireNonNull(successorCt, "successorCt 不能为 null");
        Objects.requireNonNull(keyVersion, "keyVersion 不能为 null");
    }
}
