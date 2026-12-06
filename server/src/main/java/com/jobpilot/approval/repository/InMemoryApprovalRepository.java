package com.jobpilot.approval.repository;

import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicLong;

import com.jobpilot.approval.domain.Approval;
import com.jobpilot.approval.domain.ApprovalStatus;

/**
 * 审批仓储内存实现（E.6-C，<b>临时承载</b>）。
 *
 * <h2>可靠性声明（必须如实理解，不得冒充可靠审批）</h2>
 * <ul>
 *   <li><b>不持久化</b>：本实现服务重启即丢失全部审批记录（只在
 *       {@code app.persistence.mode=memory} 时装配；{@code jdbc} 模式由
 *       {@link JdbcApprovalRepository} 写入 V18 {@code approvals} 表）；</li>
 *   <li><b>单实例</b>：{@code synchronized} 只提供当前 JVM 内的原子性，
 *       多实例部署下消费竞态不受保护；</li>
 *   <li>因此本实现只用于<b>业务逻辑与回归验证</b>，API 响应必须标注
 *       {@code persistence=in_memory}、{@code reliable=false}，
 *       不得据此执行真实投递/发送。</li>
 * </ul>
 *
 * <p>{@code jdbc} 模式的 {@link JdbcApprovalRepository#compareAndConsume} 对应单条条件 UPDATE
 * （状态 + {@code consumed_at IS NULL} + 过期条件），与 E.5-E1 的 CAS 同口径。
 */
public class InMemoryApprovalRepository implements ApprovalRepository {

    private final Map<Long, Approval> rows = new LinkedHashMap<>();

    private final AtomicLong sequence = new AtomicLong();

    @Override
    public synchronized Approval insert(Approval approval) {
        long id = approval.id() > 0 ? approval.id() : sequence.incrementAndGet();
        Approval stored = new Approval(id, approval.userId(), approval.applicationId(),
                approval.applicationVersionId(), approval.contentType(), approval.contentHash(),
                approval.versionNo(), approval.status(), approval.approvedAt(),
                approval.approvedBy(), approval.consumedAt(), approval.expiresAt(),
                approval.createdAt());
        rows.put(id, stored);
        return stored;
    }

    @Override
    public synchronized Optional<Approval> findByIdAndUserId(long id, long userId) {
        Approval row = rows.get(id);
        return row == null || row.userId() != userId ? Optional.empty() : Optional.of(row);
    }

    @Override
    public synchronized List<Approval> findByUserId(long userId) {
        List<Approval> matched = new ArrayList<>();
        for (Approval row : rows.values()) {
            if (row.userId() == userId) {
                matched.add(row);
            }
        }
        List<Approval> ordered = new ArrayList<>(matched);
        ordered.sort((left, right) -> Long.compare(right.id(), left.id()));
        return List.copyOf(ordered);
    }

    @Override
    public synchronized List<Approval> findApprovedByApplicationAndKind(
            long userId, long applicationId, String kind) {
        List<Approval> matched = new ArrayList<>();
        for (Approval row : rows.values()) {
            if (row.userId() == userId
                    && row.applicationId() == applicationId
                    && row.contentType().dbValue().equals(kind)
                    && row.status() == ApprovalStatus.APPROVED) {
                matched.add(row);
            }
        }
        return List.copyOf(matched);
    }

    @Override
    public synchronized int compareAndConsume(
            long id, long userId, ApprovalStatus expected, Instant consumedAt) {
        Approval row = rows.get(id);
        if (row == null || row.userId() != userId || row.status() != expected
                || row.consumedAt() != null) {
            return 0;
        }
        rows.put(id, row.consumed(consumedAt));
        return 1;
    }

    @Override
    public synchronized int compareAndVoid(long id, long userId, ApprovalStatus expected) {
        Approval row = rows.get(id);
        if (row == null || row.userId() != userId || row.status() != expected) {
            return 0;
        }
        rows.put(id, row.voided());
        return 1;
    }

    /**
     * 内存实现的"当前读"：无快照概念，等价于普通查询（E.7-F-E）。
     *
     * <p>不冒充数据库语义：内存实现的一致性由本类的 {@code synchronized} +
     * 服务层临界区提供，不存在 RR 快照问题。
     */
    @Override
    public synchronized Optional<Approval> findByIdentityForUpdate(
            long userId, long applicationId, long versionId) {
        for (Approval row : rows.values()) {
            if (row.userId() == userId
                    && row.applicationId() == applicationId
                    && row.applicationVersionId() == versionId) {
                return Optional.of(row);
            }
        }
        return Optional.empty();
    }

    /** 内存实现的"当前读"：同 {@link #findApprovedByApplicationAndKind}（E.7-F-E）。 */
    @Override
    public synchronized List<Approval> findApprovedByApplicationAndKindForUpdate(
            long userId, long applicationId, String kind) {
        return findApprovedByApplicationAndKind(userId, applicationId, kind);
    }

    /**
     * 空操作：单 JVM 的互斥由 {@code ApprovalService} 的临界区提供，
     * 内存实现<b>不</b>具备跨实例锁能力（不冒充）。
     */
    @Override
    public void lockApplicationForApproval(long userId, long applicationId) {
        // no-op by design
    }

    @Override
    public synchronized void clear() {
        rows.clear();
        sequence.set(0);
    }

    /** 测试辅助：某用户全部记录数。 */
    public synchronized int size(long userId) {
        int count = 0;
        for (Approval row : rows.values()) {
            if (row.userId() == userId) {
                count++;
            }
        }
        return count;
    }
}
