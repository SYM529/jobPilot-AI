package com.jobpilot.approval.service;

import java.util.Objects;

import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import com.jobpilot.approval.repository.ApprovalAuditRepository;

/**
 * 审批"被拒绝"审计的独立事务写入器（E.7-F-E，修复 F-3）。
 *
 * <h2>为什么需要独立事务</h2>
 * {@code ApprovalService} 的 {@code approve/consume/voidApproval} 都标注
 * {@code @Transactional(rollbackFor = Exception.class)}；而拒绝路径的实现是
 * "先写 {@code approval_reject} 审计，再抛 {@code BusinessException}"。
 * {@code BusinessException} 是 {@code RuntimeException} → 外层事务整体回滚 →
 * <b>那条拒绝审计跟着一起被回滚，永远查不到</b>（E.7-F-D 阶段五实测为 0 行）。
 *
 * <p>拒绝恰恰是最需要留痕的场景（谁在什么时候试图消费一个已过期/已作废的审批），
 * 因此把它放进 {@link Propagation#REQUIRES_NEW}：外层事务挂起，内层独立提交，
 * 之后外层怎么回滚都影响不到这条审计。
 *
 * <h2>边界（不得越过）</h2>
 * <ul>
 *   <li><b>只写审计</b>：本类不修改 approvals / applications 的任何状态，
 *       因此独立提交不会"错误地提交审批消费或批准状态"；</li>
 *   <li><b>必须经 Spring 代理调用</b>：本类是独立 {@code @Component}，
 *       {@code ApprovalService} 通过构造注入拿到的是代理对象；
 *       若在同类内部直接 {@code this.xxx()} 调用，{@code REQUIRES_NEW} 会静默失效；</li>
 *   <li><b>不吞异常</b>：审计写入失败时异常照常向上抛出，由外层事务回滚，
 *       绝不"审计失败但业务继续"。</li>
 * </ul>
 */
@Component
public class ApprovalRejectAuditRecorder {

    private final ApprovalAuditRepository auditLog;

    public ApprovalRejectAuditRecorder(ApprovalAuditRepository auditLog) {
        this.auditLog = Objects.requireNonNull(auditLog, "auditLog 不能为 null");
    }

    /**
     * 在独立事务中记录一条拒绝审计。
     *
     * @param userId      审批所属用户
     * @param approvalId  被拒绝的审批 id
     * @param contentHash 审批绑定的内容哈希（不写正文）
     * @param reason      拒绝原因（expired / content_mismatch / superseded_by_newer_version …）
     */
    @Transactional(propagation = Propagation.REQUIRES_NEW, rollbackFor = Exception.class)
    public void recordReject(long userId, long approvalId, String contentHash, String reason) {
        auditLog.append(userId, ApprovalAuditRepository.ACTION_APPROVAL_REJECT,
                approvalId, contentHash, reason);
    }

    /**
     * 在独立事务中记录"重新批准已终结版本被拒"（E.7-F-F-B）。
     *
     * <p>必须独立提交的原因与 {@link #recordReject} 完全相同：调用方紧接着会抛
     * {@code BusinessException(40911)}，外层事务（{@code rollbackFor = Exception}）
     * 会整体回滚；若这条审计留在外层事务里，就永远查不到。
     *
     * <p>只写 {@code action_logs}，不改 {@code approvals} 任何状态。
     */
    @Transactional(propagation = Propagation.REQUIRES_NEW, rollbackFor = Exception.class)
    public void recordReapprovalRejected(long userId, long applicationId, long approvalId,
            String contentType, int versionNo, String originalStatus) {
        auditLog.appendReapprovalRejected(userId, applicationId, approvalId,
                contentType, versionNo, originalStatus);
    }

    /**
     * 在独立事务中记录"批准非当前版本被拒"（E.10-C / N-1）。
     *
     * <p>独立提交的原因同上：调用方紧接着抛 {@code BusinessException(42210)}，
     * 外层事务（{@code rollbackFor = Exception}）整体回滚；若这条审计留在外层，
     * 就永远查不到"谁试图批准一个已被取代的版本"。
     *
     * <p>只写 {@code action_logs}（{@code action=approval_reject}，{@code entity_id=0}），
     * 不改 {@code approvals} 任何状态——因此也不存在"独立提交把错误状态提交出去"的风险。
     */
    @Transactional(propagation = Propagation.REQUIRES_NEW, rollbackFor = Exception.class)
    public void recordNonCurrentVersionRejected(long userId, long applicationId,
            long targetVersionId, String contentType, int versionNo, int currentVersionNo,
            String contentHash) {
        auditLog.appendNonCurrentVersionRejected(userId, applicationId, targetVersionId,
                contentType, versionNo, currentVersionNo, contentHash);
    }
}
