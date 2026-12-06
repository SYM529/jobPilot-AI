package com.jobpilot.claim.domain;

/**
 * 事实验证状态（{@code claims.verification_status}，ddl-spec §3.6）。
 *
 * <p><b>状态机只有这三值</b>，且<b>只能由用户动作驱动</b>：
 * <pre>
 *   needs_review --(用户确认)--> verified
 *   needs_review --(用户拒绝)--> rejected
 *   verified     --(用户修改)--> 新版本 needs_review（旧版本保持不变）
 * </pre>
 *
 * <p>禁止的转换（在 {@code ClaimService} 与数据库条件更新双重保证）：
 * <ul>
 *   <li>{@code rejected → verified}：拒绝是终态，要改就新建版本；</li>
 *   <li>{@code verified → verified}：重复确认必须返回冲突而不是静默成功；</li>
 *   <li>任何"模型自动置 verified"：本枚举不提供来自 AI 的入口。</li>
 * </ul>
 */
public enum ClaimVerificationStatus {

    /** 用户已确认（唯一允许进入匹配/生成的状态）。 */
    VERIFIED("verified"),

    /** 待人工确认（review_queue 的逻辑队列即此状态 + user_provided）。 */
    NEEDS_REVIEW("needs_review"),

    /** 用户已拒绝（终态，证据永不创建）。 */
    REJECTED("rejected");

    private final String dbValue;

    ClaimVerificationStatus(String dbValue) {
        this.dbValue = dbValue;
    }

    public String dbValue() {
        return dbValue;
    }

    public static ClaimVerificationStatus fromDbValue(String value) {
        if (value == null) {
            throw new IllegalArgumentException("verification_status 不能为 null");
        }
        for (ClaimVerificationStatus status : values()) {
            if (status.dbValue.equals(value)) {
                return status;
            }
        }
        throw new IllegalArgumentException("未知的 verification_status：" + value);
    }

    /** 是否允许被匹配/生成引用。 */
    public boolean consumable() {
        return this == VERIFIED;
    }
}
