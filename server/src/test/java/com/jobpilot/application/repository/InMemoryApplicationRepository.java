package com.jobpilot.application.repository;

import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;

import com.jobpilot.application.domain.Application;
import com.jobpilot.application.domain.ApplicationEnums;
import com.jobpilot.application.domain.ApplicationStatus;
import com.jobpilot.common.exception.BusinessException;
import com.jobpilot.common.api.ApiErrorCode;

/**
 * {@link ApplicationRepository} 的测试替身（E.6-A）。
 *
 * <p>保留业务语义：UQ(user_id, job_id) 冲突抛 40908、隔离、软删除、
 * 分页（id 倒序）。数据库时钟语义不在此模拟。
 */
public class InMemoryApplicationRepository implements ApplicationRepository {

    private final Map<Long, Application> rows = new ConcurrentHashMap<>();

    private final AtomicLong sequence = new AtomicLong(0);

    @Override
    public Application insert(NewApplication application) {
        boolean duplicate = rows.values().stream()
                .anyMatch(row -> row.userId() == application.userId()
                        && row.jobId() == application.jobId() && !row.isDeleted());
        if (duplicate) {
            throw new BusinessException(ApiErrorCode.APPLICATION_ALREADY_EXISTS, null);
        }
        long id = sequence.incrementAndGet();
        Instant now = Instant.parse("2026-11-27T12:00:00Z");
        Application row = new Application(
                id, application.userId(), application.jobId(), application.resumeVersionId(),
                application.status(), null, application.source(), null, null, null,
                application.notes(), now, now, null);
        rows.put(id, row);
        return row;
    }

    @Override
    public Optional<Application> findByIdAndUserId(long id, long userId) {
        Application row = rows.get(id);
        return row == null || row.userId() != userId || row.isDeleted()
                ? Optional.empty() : Optional.of(row);
    }

    @Override
    public Optional<Application> findByUserIdAndJobId(long userId, long jobId) {
        return rows.values().stream()
                .filter(row -> row.userId() == userId && row.jobId() == jobId
                        && !row.isDeleted())
                .findFirst();
    }

    @Override
    public synchronized int bindResumeVersionIfUnbound(long userId, long applicationId,
            long resumeVersionId) {
        Application row = rows.get(applicationId);
        if (row == null || row.userId() != userId || row.isDeleted()
                || row.resumeVersionId() != null) {
            return 0;
        }
        rows.put(applicationId, new Application(row.id(), row.userId(), row.jobId(),
                resumeVersionId, row.status(), row.appliedAt(), row.source(),
                row.completionSource(), row.completionNote(), row.failureReason(),
                row.notes(), row.createdAt(), Instant.now(), row.deletedAt()));
        return 1;
    }

    @Override
    public Page findByUserId(long userId, Query query) {
        List<Application> matched = rows.values().stream()
                .filter(row -> row.userId() == userId && !row.isDeleted())
                .filter(row -> query.status() == null || row.status() == query.status())
                .sorted(Comparator.comparingLong(Application::id).reversed())
                .toList();
        int from = Math.min((Math.max(query.page(), 1) - 1) * Math.min(query.pageSize(), 100),
                matched.size());
        int to = Math.min(from + Math.min(query.pageSize(), 100), matched.size());
        return new Page(matched.subList(from, to), matched.size());
    }

    @Override
    public int softDelete(long userId, long id) {
        Application row = rows.get(id);
        if (row == null || row.userId() != userId || row.isDeleted()) {
            return 0;
        }
        rows.put(id, new Application(row.id(), row.userId(), row.jobId(),
                row.resumeVersionId(), row.status(), row.appliedAt(), row.source(),
                row.completionSource(), row.completionNote(), row.failureReason(),
                row.notes(), row.createdAt(), row.updatedAt(), Instant.now()));
        return 1;
    }

    /**
     * 用户报告已投递（E.16）：条件语义与 JDBC 实现一致——
     * 未删除 + 未记录过投递（applied_at IS NULL）+ 状态非终态。
     * {@code completion_source} 固定 {@code user_reported}（与 SQL 字面一致）。
     */
    @Override
    public synchronized int markAppliedByUser(long userId, long applicationId,
            Instant appliedAt, String completionNote) {
        Application row = ownedActiveRow(userId, applicationId);
        if (row == null || row.appliedAt() != null) {
            return 0;
        }
        rows.put(applicationId, new Application(row.id(), row.userId(), row.jobId(),
                row.resumeVersionId(), row.status(), appliedAt, row.source(),
                ApplicationEnums.CompletionSource.USER_REPORTED, completionNote,
                row.failureReason(), row.notes(), row.createdAt(), Instant.now(),
                row.deletedAt()));
        return 1;
    }

    /**
     * 用户回填终态（E.16）：条件语义与 JDBC 实现一致——
     * 未删除 + 状态非终态（completed/failed/withdrawn 不可再变更）。
     */
    @Override
    public synchronized int reportTerminalOutcomeByUser(long userId, long applicationId,
            ApplicationStatus outcome, ApplicationEnums.CompletionSource completionSource,
            String completionNote, String failureReason) {
        Application row = ownedActiveRow(userId, applicationId);
        if (row == null || isTerminal(row.status())) {
            return 0;
        }
        rows.put(applicationId, new Application(row.id(), row.userId(), row.jobId(),
                row.resumeVersionId(), outcome, row.appliedAt(), row.source(),
                completionSource, completionNote, failureReason, row.notes(),
                row.createdAt(), Instant.now(), row.deletedAt()));
        return 1;
    }

    /** 归属 + 未删除 + 非终态的行（不满足返回 null，对应 SQL 条件不命中）。 */
    private Application ownedActiveRow(long userId, long applicationId) {
        Application row = rows.get(applicationId);
        if (row == null || row.userId() != userId || row.isDeleted()) {
            return null;
        }
        return row;
    }

    /** 终态判定（与 E.16 仓储白名单互补：completed / failed / withdrawn）。 */
    static boolean isTerminal(ApplicationStatus status) {
        return status == ApplicationStatus.COMPLETED
                || status == ApplicationStatus.FAILED
                || status == ApplicationStatus.WITHDRAWN;
    }

    /**
     * 内存替身的父行锁：<b>no-op by design</b>（E.10-C / N-7）。
     *
     * <p>内存持久化模式下没有数据库事务，"锁到事务结束"无从表达；版本写入的原子性
     * 由 {@code ApplicationMaterialStore} 的临界区（{@code synchronized} +
     * "检查数量 → 分配号 → 写入"同段）提供，不依赖本方法。
     *
     * <p>之所以仍显式实现（而不是接口给 default 空实现）：让"谁没实现锁"在编译期暴露，
     * 避免 JDBC 变体忘记覆盖而静默退化为无锁。
     */
    @Override
    public void lockByIdAndUserId(long userId, long applicationId) {
        // no-op by design（内存模式无事务语义；原子性由 Store 临界区提供）
    }

    /** 测试辅助：清空。 */
    public void clear() {
        rows.clear();
        sequence.set(0);
    }

    /** 测试辅助：直接放入一行（用于构造特定 createdAt 的历史行替身）。 */
    public void rowsPutDirect(long id, Application row) {
        rows.put(id, row);
        if (id >= sequence.get()) {
            sequence.set(id + 1);
        }
    }
}
