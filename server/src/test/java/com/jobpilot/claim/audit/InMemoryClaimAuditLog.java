package com.jobpilot.claim.audit;

import java.util.ArrayList;
import java.util.List;

/**
 * {@link ClaimAuditLog} 的测试替身：只记录"发生过哪些动作"，不落库。
 *
 * <p>它的价值在于断言<b>顺序</b>：确认时审计必须早于证据创建
 * （证据的 {@code confirmationLogId} 指向这条审计的 id）。
 */
public class InMemoryClaimAuditLog implements ClaimAuditLog {

    private long sequence = 0;

    private final List<Entry> entries = new ArrayList<>();

    @Override
    public synchronized long record(
            long userId, ClaimAuditAction action, long claimRowId,
            String beforeJson, String afterJson) {
        long id = ++sequence;
        entries.add(new Entry(id, userId, action, claimRowId, beforeJson, afterJson));
        return id;
    }

    public synchronized List<Entry> entries() {
        return List.copyOf(entries);
    }

    public synchronized int size() {
        return entries.size();
    }

    /** 审计条目。 */
    public record Entry(
            long id, long userId, ClaimAuditAction action, long claimRowId,
            String beforeJson, String afterJson) {
    }
}
