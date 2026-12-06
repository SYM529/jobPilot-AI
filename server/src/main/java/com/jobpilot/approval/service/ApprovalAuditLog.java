package com.jobpilot.approval.service;

import java.time.Clock;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicLong;

import com.jobpilot.approval.repository.ApprovalAuditRepository;

/**
 * 审批审计的<b>内存实现</b>（E.6-C 引入；E.7-D 抽出 {@link ApprovalAuditRepository}
 * 端口后作为临时适配）。
 *
 * <p><b>非持久化（如实声明）</b>：记录保存在进程内列表，<b>重启即丢</b>；
 * 只保证"当前进程内的完整留痕"。本实现只在 {@code app.persistence.mode=memory}
 * 时装配；{@code jdbc} 模式由 {@code JdbcApprovalAuditRepository} 写入
 * {@code action_logs}（重启保留）。在内存模式下，审批仍是
 * {@code persistence=in_memory} / {@code reliable=false}。
 *
 * <p>写入内容仅 id / 动作 / 哈希 / 原因；不含材料正文与任何凭据。
 */
public class ApprovalAuditLog implements ApprovalAuditRepository {

    private final AtomicLong sequence = new AtomicLong();

    private final List<Entry> entries = new ArrayList<>();

    private final Clock clock;

    public ApprovalAuditLog(Clock clock) {
        this.clock = clock;
    }

    @Override
    public synchronized Entry append(
            long userId, String action, long approvalId, String contentHash, String reason) {
        Entry entry = new Entry(sequence.incrementAndGet(), userId, action, ENTITY_APPROVAL,
                approvalId, contentHash, clock.instant(), reason);
        entries.add(entry);
        return entry;
    }

    @Override
    public synchronized List<Entry> forUser(long userId) {
        List<Entry> matched = new ArrayList<>();
        for (Entry entry : entries) {
            if (entry.userId() == userId) {
                matched.add(entry);
            }
        }
        return List.copyOf(matched);
    }

    @Override
    public synchronized List<Entry> forApproval(long userId, long approvalId) {
        List<Entry> matched = new ArrayList<>();
        for (Entry entry : entries) {
            if (entry.userId() == userId && entry.entityId() == approvalId) {
                matched.add(entry);
            }
        }
        return List.copyOf(matched);
    }

    /** 测试支持：清空（不在端口内——JDBC 审计是 append-only，不提供清空能力）。 */
    public synchronized void clear() {
        entries.clear();
        sequence.set(0);
    }
}
