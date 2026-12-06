package com.jobpilot.approval.domain;

/**
 * 审批状态（对齐冻结 DDL {@code approvals.status} 的 5 值枚举，E.6-C）。
 *
 * <p><b>本阶段实现范围（如实声明）</b>：只实现 {@link #APPROVED} / {@link #VOIDED} /
 * {@link #CONSUMED} 三值——即"用户主动批准 → 单次消费 / 作废"这条闭环。
 * 冻结枚举中的 {@code drafted} / {@code reviewed} 属于"起草/复核"前置流程，
 * 当前材料生成直接产出草稿（drafted 语义在 application_versions/generator 上表达），
 * 审批环节不需要再建一条 drafted 记录；实现后未使用不影响列取值合法性。
 *
 * <p>状态流转（单向，CAS 守卫）：
 * <pre>
 *   APPROVED ──consume──▶ CONSUMED（终态，不可再消费）
 *      └──────void──────▶ VOIDED（终态；内容更新/用户撤销）
 * </pre>
 */
public enum ApprovalStatus {

    /** 用户已主动批准（唯一可用于消费的状态）。 */
    APPROVED("approved"),

    /** 已作废：用户撤销，或被同一材料类型的新批准取代。 */
    VOIDED("voided"),

    /** 已消费（终态）：审批只允许被使用一次。 */
    CONSUMED("consumed");

    private final String dbValue;

    ApprovalStatus(String dbValue) {
        this.dbValue = dbValue;
    }

    public String dbValue() {
        return dbValue;
    }

    public static ApprovalStatus fromDbValue(String value) {
        for (ApprovalStatus status : values()) {
            if (status.dbValue.equals(value)) {
                return status;
            }
        }
        throw new IllegalArgumentException("未知审批状态：" + value);
    }
}
