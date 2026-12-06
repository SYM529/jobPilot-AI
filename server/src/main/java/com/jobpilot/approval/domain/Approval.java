package com.jobpilot.approval.domain;

import java.time.Instant;
import java.util.Objects;

import com.jobpilot.application.domain.ApplicationVersionKind;

/**
 * 审批记录（E.6-C，对齐冻结 DDL {@code approvals}）。
 *
 * <p><b>绑定语义（不可变形）</b>：
 * <ul>
 *   <li>审批绑定<b>确切的</b> {@code applicationVersionId} + {@code contentHash}
 *       + {@code contentType} + {@code versionNo}——不是"某份申请"的泛化授权；</li>
 *   <li>内容任何变化（新版本 / 同版本哈希漂移）都会使旧审批失去授权意义，
 *       消费时以 42208/42210 拒绝；</li>
 *   <li>{@code consumedAt} 非空即已消费（终态）；{@code expiresAt} 可空（空=不过期）；</li>
 *   <li><b>审批 ≠ 投递/发送</b>：本类不含任何执行结果字段，消费只翻转状态并留痕。</li>
 * </ul>
 *
 * <p><b>持久化边界（如实声明）</b>：{@code approvals} 表由 V18 创建。
 * <ul>
 *   <li>{@code app.persistence.mode=memory}：记录承载在内存仓储中——<b>服务重启即丢失</b>，
 *       不能作为真实投递的可靠依据；</li>
 *   <li>{@code app.persistence.mode=jdbc}：由 {@code JdbcApprovalRepository} 落库——
 *       重启后保留，字段与本 record 一致。</li>
 * </ul>
 * 任何模式下「审批」都不等于「投递成功」。
 *
 * <p><b>{@code approvedBy}（Q-19 已裁决，E.7-D 落地）</b>：类型对应数据库
 * {@code BIGINT NULL}（V18 列 + FK → {@code users(id)}）。取值<b>只能由服务端
 * 从认证上下文写入</b>（当前业务下 = 申请人本人），客户端请求体不含该字段，
 * 伪造会被全局严格反序列化拒绝（未知字段 → 400）。可空不表示可以省略：
 * 正常批准一定写值，NULL 保留给未来"无个人批准人"的系统动作（不实现代审批）。
 */
public record Approval(
        long id,
        long userId,
        long applicationId,
        long applicationVersionId,
        ApplicationVersionKind contentType,
        String contentHash,
        int versionNo,
        ApprovalStatus status,
        Instant approvedAt,
        Long approvedBy,
        Instant consumedAt,
        Instant expiresAt,
        Instant createdAt) {

    public Approval {
        Objects.requireNonNull(contentType, "contentType 不能为 null");
        Objects.requireNonNull(contentHash, "contentHash 不能为 null");
        Objects.requireNonNull(status, "status 不能为 null");
        Objects.requireNonNull(approvedAt, "approvedAt 不能为 null");
        Objects.requireNonNull(createdAt, "createdAt 不能为 null");
        if (contentHash.length() != 64) {
            throw new IllegalArgumentException("contentHash 必须是 64 位 SHA-256 十六进制");
        }
    }

    /** 是否可被消费（仅当 APPROVED 且未过期、未消费）。 */
    public boolean consumableAt(Instant now) {
        if (status != ApprovalStatus.APPROVED || consumedAt != null) {
            return false;
        }
        return expiresAt == null || now.isBefore(expiresAt);
    }

    /** 状态流转：消费（CAS 前的候选值；仓储以原子条件更新落地）。 */
    public Approval consumed(Instant at) {
        return new Approval(id, userId, applicationId, applicationVersionId, contentType,
                contentHash, versionNo, ApprovalStatus.CONSUMED, approvedAt, approvedBy,
                at, expiresAt, createdAt);
    }

    /** 状态流转：作废。 */
    public Approval voided() {
        return new Approval(id, userId, applicationId, applicationVersionId, contentType,
                contentHash, versionNo, ApprovalStatus.VOIDED, approvedAt, approvedBy,
                consumedAt, expiresAt, createdAt);
    }
}
