package com.jobpilot.approval.repository;

import java.util.List;
import java.util.Optional;

import com.jobpilot.approval.domain.Approval;
import com.jobpilot.approval.domain.ApprovalStatus;

/**
 * 审批仓储（E.6-C）。
 *
 * <p><b>实现与持久化边界</b>：
 * <ul>
 *   <li>{@code app.persistence.mode=memory}（默认）：进程内存实现——重启即丢、单实例，
 *       不能作为真实投递的可靠依据；</li>
 *   <li>{@code app.persistence.mode=jdbc}：由 {@link JdbcApprovalRepository} 承载
 *       {@code approvals}（V18）——重启后保留；消费/作废用单条条件 UPDATE，
 *       审批/消费路径先取 {@code applications} 父行锁，保证跨实例串行化与原子消费。</li>
 * </ul>
 * 任何模式下「批准」都不等于「已投递」。
 *
 * <p>本接口的 {@link #compareAndConsume} 语义对应 JDBC 实现中的条件 UPDATE 契约。
 */
public interface ApprovalRepository {

    /** 新建审批（status=APPROVED）。 */
    Approval insert(Approval approval);

    /** 按 id + 用户查询（跨用户返回 empty，不泄露存在性）。 */
    Optional<Approval> findByIdAndUserId(long id, long userId);

    /**
     * 按 id + 用户读取<b>当前读</b>（{@code FOR UPDATE}），用于消费路径获取权威状态
     * （E.10-C / N-2）。
     *
     * <p><b>为什么需要</b>：{@code consume} 必须先取得 {@code applicationId} 才能去锁
     * {@code applications} 父行，而这次"仅为定位"的读取在 REPEATABLE READ 下会建立事务快照。
     * 锁父行之后再用<b>当前读</b>重取同一审批行，状态/`consumed_at` 才是最新的——
     * 避免"锁后仍按旧快照判断是否可消费"。
     *
     * <p><b>锁顺序</b>：调用方必须已持有 {@code applications} 父行锁，
     * 与 {@code approve} 保持 applications → approvals 的同一顺序，不引入反转。
     *
     * <p>默认实现退化为 {@link #findByIdAndUserId}（内存实现无快照概念）。
     */
    default Optional<Approval> findByIdAndUserIdForUpdate(long id, long userId) {
        return findByIdAndUserId(id, userId);
    }

    /** 某用户的全部审批（新→旧）。 */
    List<Approval> findByUserId(long userId);

    /**
     * 某申请某材料类型下 status=APPROVED 的记录（用于"新批准取代旧批准"）。
     */
    List<Approval> findApprovedByApplicationAndKind(long userId, long applicationId, String kind);

    /**
     * 按 (user, application, version) 精确读取审批行，<b>当前读</b>（{@code FOR UPDATE}）。
     *
     * <p><b>为什么需要"当前读"版本（E.7-F-E 方案 A）</b>：MySQL 默认 REPEATABLE READ，
     * 普通 {@code SELECT} 是<b>一致性读</b>——它读的是事务第一次一致性读时建立的快照。
     * 并发批准时，先到的那个事务提交后，后到的事务即使已经拿到 {@code applications}
     * 行锁，后续的普通 SELECT 仍然读旧快照，看不到对方刚插入的 APPROVED：
     * <ul>
     *   <li>同版本 → 幂等判断失效 → 再插一次 → 撞唯一键（DuplicateKeyException）；</li>
     *   <li>不同版本 → 作废判断失效 → 两条 APPROVED 并存。</li>
     * </ul>
     * 当前读绕过快照、直接读最新已提交版本，是"锁后再判"能成立的前提。
     *
     * <p>内存实现无快照概念，等价于普通查询。
     */
    Optional<Approval> findByIdentityForUpdate(long userId, long applicationId, long versionId);

    /**
     * 同 {@link #findApprovedByApplicationAndKind}，但为<b>当前读</b>（{@code FOR UPDATE}）。
     *
     * <p>用于"新批准取代旧批准"的决策：必须看到其他事务刚提交的 APPROVED 才能正确作废，
     * 否则会漏作废而留下两条有效批准（E.7-F-E 方案 A）。
     */
    List<Approval> findApprovedByApplicationAndKindForUpdate(
            long userId, long applicationId, String kind);

    /**
     * 锁定"批准临界区"的租户行（E.7-D1，跨实例并发控制）。
     *
     * <p>JDBC 实现：{@code SELECT id FROM applications WHERE user_id=? AND id=? FOR UPDATE}
     * ——同一 {@code (userId, applicationId)} 的批准事务在此串行化，
     * 从而"检查幂等 → 作废旧批准 → 插入新批准"在多实例下也只有一条 APPROVED。
     *
     * <p>内存实现：空操作（单 JVM 已由 {@code ApprovalService} 的临界区保护；
     * 该方法在内存实现上不提供、也不宣称任何跨实例保证）。
     *
     * <p><b>前提</b>：必须在与服务层相同的事务内调用，且 JDBC 仓储与审计共用
     * 同一 {@code DataSource}/{@code JdbcTemplate}——否则锁不覆盖后续写入。
     */
    void lockApplicationForApproval(long userId, long applicationId);

    /**
     * 原子消费（CAS）：仅当当前状态为 {@code expected}、未消费时置为 CONSUMED。
     *
     * @return 1 = 本次消费生效；0 = 状态已被别人改过（并发/重复消费）
     */
    int compareAndConsume(long id, long userId, ApprovalStatus expected, java.time.Instant consumedAt);

    /**
     * 原子作废（CAS）：仅当当前状态为 {@code expected} 时置为 VOIDED。
     *
     * @return 1 = 本次作废生效；0 = 状态已变化
     */
    int compareAndVoid(long id, long userId, ApprovalStatus expected);

    /** 测试辅助：清空（内存实现专有；JDBC 实现不提供清空能力，故不进入生产契约）。 */
    void clear();
}
