package com.jobpilot.claim.audit;

/**
 * 事实确认动作的审计动作名（写入 {@code action_logs.action}）。
 *
 * <p>取值来自冻结设计明确列出的形态：{@code claim_confirm / claim_modify / claim_reject}
 * （ddl-spec §3.15 字段说明引用 DB L305/L442）。<b>不擅自新增</b>如
 * {@code claim_submit} 之类未定义动作——提交（进入 review_queue）在设计里没有审计行。
 */
public enum ClaimAuditAction {

    /** 用户确认事实。 */
    CLAIM_CONFIRM("claim_confirm"),

    /** 用户修改事实（产生新版本）。 */
    CLAIM_MODIFY("claim_modify"),

    /** 用户拒绝事实。 */
    CLAIM_REJECT("claim_reject");

    private final String dbValue;

    ClaimAuditAction(String dbValue) {
        this.dbValue = dbValue;
    }

    public String dbValue() {
        return dbValue;
    }
}
