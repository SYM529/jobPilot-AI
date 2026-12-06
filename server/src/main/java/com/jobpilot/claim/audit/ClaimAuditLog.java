package com.jobpilot.claim.audit;

/**
 * 事实审计端口（写入 {@code action_logs}）。
 *
 * <p><b>为什么先写审计</b>：设计规定 {@code claim_evidence.confirmation_log_id}
 * 必须指向一条已存在的 {@code action_logs} 行（ddl-spec §3.7 FK3），
 * 因此时序不可颠倒：审计 → 证据 → 状态（DB L318「顺序不可颠倒」）。
 *
 * <p>端口化的理由：{@code action_logs.entity_id} 的类型是 **Q-20 待决项**
 * （ddl-spec §3.15）。本阶段按"DB L305 唯一的实际用法"取 BIGINT 生成候选迁移，
 * 但把写入藏在端口后面——若裁决改为 VARCHAR，只需换实现，服务层不动。
 */
public interface ClaimAuditLog {

    /**
     * 记录一次确认动作。
     *
     * @param userId     归属用户
     * @param action     动作名
     * @param claimRowId 目标 Claim 的<b>主键</b>（{@code claims.id}，不是业务 ID）
     * @param beforeJson 变更前快照（可为 null）
     * @param afterJson  变更后快照（可为 null）
     * @return 审计记录主键（供 {@code confirmation_log_id} 引用）
     */
    long record(
            long userId, ClaimAuditAction action, long claimRowId,
            String beforeJson, String afterJson);
}
