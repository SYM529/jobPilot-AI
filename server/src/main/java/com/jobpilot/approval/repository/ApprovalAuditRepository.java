package com.jobpilot.approval.repository;

import java.time.Instant;
import java.util.List;

/**
 * 审批审计仓储端口（E.7-D；对应表 {@code action_logs}，{@code entity_type='approval'}）。
 *
 * <p>对齐冻结 {@code action_logs} 语义（action / entity_type / entity_id /
 * content_hash / 时间 / 原因），<b>只追加、不修改、不删除</b>。
 *
 * <p><b>不记录正文</b>：{@link Entry} 只有 id 与哈希，不放材料正文、简历内容、
 * 令牌或任何密钥——审计表是长期保留的，个人信息不该为了"方便排查"复制一份。
 *
 * <p><b>持久化状态（如实声明）</b>：{@code action_logs} 表由 V12 建立，迁移已执行到 V22。
 * 实现由 {@code app.persistence.mode} 决定：{@code memory} 使用 {@code ApprovalAuditLog}
 * （重启即丢失）；{@code jdbc} 使用 {@code JdbcApprovalAuditRepository}（落库保留）。
 */
public interface ApprovalAuditRepository {

    /** 审批请求（创建即批准）。 */
    String ACTION_APPROVAL_REQUEST = "approval_request";

    /** 审批作废（用户撤销 / 被新批准取代）。 */
    String ACTION_APPROVAL_VOID = "approval_void";

    /** 审批消费。 */
    String ACTION_APPROVAL_CONSUME = "approval_consume";

    /** 审批操作被拒绝（附原因）。 */
    String ACTION_APPROVAL_REJECT = "approval_reject";

    /**
     * 重新批准被拒绝：该版本已存在历史审批终态（E.7-F-F-B）。
     *
     * <p>与 {@link #ACTION_APPROVAL_REJECT} 分开：后者是"消费/作废被拒"，
     * 本事件是"**重新批准**一个已终结版本被拒"，语义与排查入口都不同，
     * 混用会让"某版本被反复重批"这种真实运维信号淹没在消费拒绝里。
     *
     * <p>{@code action_logs.action} 为 {@code VARCHAR(64)}，本值 30 字符，安全。
     */
    String ACTION_APPROVAL_REAPPROVAL_REJECTED = "approval_reapproval_rejected";

    /** {@code action_logs.entity_type} 取值。 */
    String ENTITY_APPROVAL = "approval";

    /**
     * 单条审计记录。
     *
     * @param sequence JDBC 实现 = {@code action_logs.id}；内存实现 = 进程内递增序号
     * @param reason   拒绝/作废原因（成功留痕为 null；不写正文）
     */
    record Entry(
            long sequence,
            long userId,
            String action,
            String entityType,
            long entityId,
            String contentHash,
            Instant at,
            String reason) {
    }

    /** 追加一条审计（返回落库后的记录）。 */
    Entry append(long userId, String action, long approvalId, String contentHash, String reason);

    /**
     * 记录一次"重新批准已终结版本"的拒绝（E.7-F-F-B）。
     *
     * <p><b>为什么不需要新增列/迁移</b>：{@code action_logs} 没有 application_id、
     * content_type、version_no 列，但它有 {@code entity_type} + {@code entity_id}
     * 与 {@code after_json}（JSON）。这里用
     * {@code entity_type='approval', entity_id=approvalId} 关联**原审批行**，
     * 其余上下文（申请 id、材料类型、版本号、原状态、拒绝原因）写入
     * {@code after_json.reason} 的稳定键值串，**不触碰冻结 DDL**。
     *
     * <p>默认实现直接复用 {@link #append}，所以 JDBC 与内存实现**无需改动**，
     * 两者天然产生同一个事件类型与同一份载荷——这本身就是"两种持久化语义一致"的一部分。
     *
     * @param userId         审批所属用户（写入 {@code user_id} 列）
     * @param applicationId  所属申请（写入载荷，便于按申请排查）
     * @param approvalId     被拒绝重新批准的那条历史审批（写入 {@code entity_id}）
     * @param contentType    材料类型（{@code resume/cover/greeting/reply}）
     * @param versionNo      版本号
     * @param originalStatus 原审批状态（{@code voided} / {@code consumed} …）
     */
    default Entry appendReapprovalRejected(long userId, long applicationId, long approvalId,
            String contentType, int versionNo, String originalStatus) {
        String reason = "version_terminal"
                + ";applicationId=" + applicationId
                + ";contentType=" + contentType
                + ";versionNo=" + versionNo
                + ";originalStatus=" + originalStatus;
        return append(userId, ACTION_APPROVAL_REAPPROVAL_REJECTED, approvalId, null, reason);
    }

    /**
     * 记录一次"批准非当前版本"的拒绝（E.10-C / N-1）。
     *
     * <p><b>与另外两个拒绝事件的区别</b>：
     * <ul>
     *   <li>{@link #ACTION_APPROVAL_REJECT}（{@code recordReject}）针对"已存在的审批行"
     *       被拒绝消费/消费失败；</li>
     *   <li>{@code approval_reapproval_rejected} 针对"重新批准已终结版本"；</li>
     *   <li>本事件针对"目标版本已被更新版本取代、此前也没有任何审批行"——
     *       此时<b>根本没有审批行</b>可关联。</li>
     * </ul>
     *
     * <p><b>entity_id 为什么是 0</b>：{@code action_logs.entity_id} 在审批语境下等于
     * {@code approvals.id}（自增，从 1 开始）。此处没有审批行，若写入 versionId 会与
     * 某个真实 approvalId 撞号，把这条审计错误地挂到别人的审批轨迹里（{@code forApproval}
     * 会把它查出来）。因此固定写 0，申请/版本/水位上下文全部放进 {@code after_json.reason}
     * 的稳定键值串——不触碰冻结 DDL。
     *
     * <p>作为接口默认方法，JDBC 与内存实现无需改动，两者产生同一事件与同一份载荷。
     */
    default Entry appendNonCurrentVersionRejected(long userId, long applicationId,
            long targetVersionId, String contentType, int versionNo, int currentVersionNo,
            String contentHash) {
        String reason = "not_current_version"
                + ";applicationId=" + applicationId
                + ";targetVersionId=" + targetVersionId
                + ";contentType=" + contentType
                + ";versionNo=" + versionNo
                + ";currentVersionNo=" + currentVersionNo;
        return append(userId, ACTION_APPROVAL_REJECT, 0L, contentHash, reason);
    }

    /** 某用户全部审计记录（追加序）。 */
    List<Entry> forUser(long userId);

    /** 某审批的全部审计记录（追加序）。 */
    List<Entry> forApproval(long userId, long approvalId);
}
