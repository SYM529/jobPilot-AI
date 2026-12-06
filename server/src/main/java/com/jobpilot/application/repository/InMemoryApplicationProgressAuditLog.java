package com.jobpilot.application.repository;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;

/**
 * {@link ApplicationProgressAuditLog} 的内存实现（E.16，仅 {@code memory} 模式装配）。
 *
 * <p><b>持久化状态（如实声明，与审批审计内存实现同一口径）</b>：进程内存承载、
 * 重启即丢失、单实例；{@code jdbc} 模式由 {@link JdbcApplicationProgressAuditLog}
 * 写入 {@code action_logs}（V12，重启保留，两者事件与载荷语义一致）。
 */
public class InMemoryApplicationProgressAuditLog implements ApplicationProgressAuditLog {

    private final Map<Long, List<Entry>> byUser = new ConcurrentHashMap<>();

    private final AtomicLong sequence = new AtomicLong();

    @Override
    public Entry append(long userId, String action, long applicationId, String summary) {
        Entry entry = new Entry(sequence.incrementAndGet(), userId, action,
                ENTITY_APPLICATION, applicationId, Instant.now(), summary);
        byUser.computeIfAbsent(userId, key -> new ArrayList<>()).add(entry);
        return entry;
    }

    @Override
    public List<Entry> forUser(long userId) {
        return List.copyOf(byUser.getOrDefault(userId, List.of()));
    }

    @Override
    public List<Entry> forApplication(long userId, long applicationId) {
        return byUser.getOrDefault(userId, List.of()).stream()
                .filter(entry -> entry.entityId() == applicationId)
                .toList();
    }
}
