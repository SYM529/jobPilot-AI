package com.jobpilot.review.repository;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicLong;

import com.jobpilot.common.api.ApiErrorCode;
import com.jobpilot.common.exception.BusinessException;
import com.jobpilot.review.domain.ClaimReviewRecord;
import com.jobpilot.review.domain.ClaimReviewStatus;
import com.jobpilot.review.domain.ClaimReviewTask;

/**
 * 内存实现（E.20-F）：语义与未来 JDBC 实现逐条对齐，<b>但数据在进程内存，重启即丢失</b>。
 *
 * <p>用途有两个，必须分清：
 * <ol>
 *   <li><b>测试替身</b>：让服务层/端点层在没有数据库时也能被完整验证；</li>
 *   <li><b>{@code persistence=memory} 模式下的当前实现</b>：此时复核记录<b>不是持久化的</b>，
 *       界面与报告都必须如实标注（这也是本阶段停在"迁移提案"而没有做界面的原因）。</li>
 * </ol>
 *
 * <p>并发：所有方法 {@code synchronized}，等价于未来数据库的唯一索引 + 行锁语义；
 * {@link #updateIfRevision} 用 revision 比较实现乐观锁。
 */
public class InMemoryClaimReviewRepository implements ClaimReviewRepository {

    private final Map<Long, ClaimReviewTask> tasks = new LinkedHashMap<>();

    private final Map<Long, List<ClaimReviewRecord>> recordsByTask = new LinkedHashMap<>();

    private final AtomicLong taskSequence = new AtomicLong();

    private final AtomicLong recordSequence = new AtomicLong();

    @Override
    public synchronized ClaimReviewTask insert(ClaimReviewTask task) {
        if (task.id() != 0) {
            throw new IllegalArgumentException("新建任务不接受客户端指定的 id");
        }
        for (ClaimReviewTask existing : tasks.values()) {
            if (existing.userId() == task.userId()
                    && existing.status().isOpen()
                    && existing.sameTarget(task.claimFamilyId(), task.applicationVersionId())) {
                throw new BusinessException(ApiErrorCode.CLAIM_REVIEW_ALREADY_OPEN, null);
            }
        }
        long id = taskSequence.incrementAndGet();
        ClaimReviewTask stored = new ClaimReviewTask(id, task.userId(), task.claimFamilyId(),
                task.claimId(), task.claimVersionNo(), task.applicationId(),
                task.applicationVersionId(), task.materialVersionNo(), task.status(), task.note(),
                task.reviewedBy(), task.reviewedAt(), task.revision(), task.createdAt(),
                task.updatedAt());
        tasks.put(id, stored);
        recordsByTask.put(id, new ArrayList<>());
        return stored;
    }

    @Override
    public synchronized Optional<ClaimReviewTask> findByIdAndUserId(long taskId, long userId) {
        ClaimReviewTask task = tasks.get(taskId);
        if (task == null || task.userId() != userId) {
            return Optional.empty();
        }
        return Optional.of(task);
    }

    @Override
    public synchronized Optional<ClaimReviewTask> findOpen(
            long userId, long applicationVersionId, String claimFamilyId) {
        return tasks.values().stream()
                .filter(task -> task.userId() == userId && task.status().isOpen())
                .filter(task -> task.sameTarget(claimFamilyId, applicationVersionId))
                .findFirst();
    }

    @Override
    public synchronized List<ClaimReviewTask> findByUserId(
            long userId, ClaimReviewStatus status, int page, int pageSize) {
        int safePage = Math.max(page, 1);
        int safeSize = Math.min(Math.max(pageSize, 1), 100);
        return tasks.values().stream()
                .filter(task -> task.userId() == userId)
                .filter(task -> status == null || task.status() == status)
                .sorted(Comparator.comparingLong(ClaimReviewTask::id).reversed())
                .skip((long) (safePage - 1) * safeSize)
                .limit(safeSize)
                .toList();
    }

    @Override
    public synchronized long countByUserId(long userId, ClaimReviewStatus status) {
        return tasks.values().stream()
                .filter(task -> task.userId() == userId)
                .filter(task -> status == null || task.status() == status)
                .count();
    }

    @Override
    public synchronized boolean updateIfRevision(ClaimReviewTask task, int expectedRevision) {
        ClaimReviewTask current = tasks.get(task.id());
        if (current == null || current.userId() != task.userId()) {
            return false;
        }
        if (current.revision() != expectedRevision) {
            return false;
        }
        tasks.put(task.id(), task);
        return true;
    }

    @Override
    public synchronized Optional<ClaimReviewRecord> submit(
            ClaimReviewTask updated, int expectedRevision, ClaimReviewRecord record) {
        ClaimReviewTask current = tasks.get(updated.id());
        if (current == null || current.userId() != updated.userId()) {
            return Optional.empty();
        }
        if (current.revision() != expectedRevision) {
            return Optional.empty();
        }
        // E.20-F-S：record.revision 必须对应"提交后"的任务 revision（expectedRevision+1）。
        // 不匹配属编程错误（服务层推导错误），立即拒绝，不做静默修正。
        if (record.revision() != expectedRevision + 1) {
            throw new IllegalArgumentException(
                    "record.revision(" + record.revision() + ") 必须等于 expectedRevision+1("
                            + (expectedRevision + 1) + ")");
        }
        // 原子边界修复（E.20-F-S）：所有可能失败的操作先执行，不可失败的操作最后执行。
        // 旧顺序是 put 任务 → 构造 stored（可能抛异常）→ add，record 非法时会留下
        // "任务 revision 已推进但没有历史记录"的半成品。
        // 现顺序：构造 stored（唯一可能抛异常的步骤，失败时任务未动）→
        //         记录容器预检查（异常则任务未动）→ put 任务 → add 记录（均不可失败）。
        long id = recordSequence.incrementAndGet();
        ClaimReviewRecord stored = new ClaimReviewRecord(id, record.taskId(), record.userId(),
                record.status(), record.revision(), record.note(), record.reviewedBy(),
                record.createdAt());
        List<ClaimReviewRecord> history = recordsByTask.get(updated.id());
        if (history == null) {
            // 内部状态损坏（insert 后容器不应消失）：任务保持原状，显式失败
            return Optional.empty();
        }
        tasks.put(updated.id(), updated);
        history.add(stored);
        return Optional.of(stored);
    }

    @Override
    public synchronized List<ClaimReviewRecord> findRecords(long userId, long taskId) {
        ClaimReviewTask task = tasks.get(taskId);
        if (task == null || task.userId() != userId) {
            return List.of();
        }
        return List.copyOf(recordsByTask.getOrDefault(taskId, List.of()));
    }

    @Override
    public synchronized long countByUserIdAndClaimFamily(
            long userId, String claimFamilyId, ClaimReviewStatus status) {
        return tasks.values().stream()
                .filter(task -> task.userId() == userId)
                .filter(task -> task.claimFamilyId().equals(claimFamilyId))
                .filter(task -> status == null || task.status() == status)
                .count();
    }

    @Override
    public synchronized void clear() {
        tasks.clear();
        recordsByTask.clear();
        taskSequence.set(0);
        recordSequence.set(0);
    }
}
