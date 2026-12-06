package com.jobpilot.application.domain;

/** 引用角色（{@code generation_claim_refs.claim_role}，冻结 ENUM 两值）。 */
public enum GenerationClaimRefRole {

    /** 主证据。 */
    PRIMARY("primary"),

    /** 辅助证据。 */
    SUPPORTING("supporting");

    private final String dbValue;

    GenerationClaimRefRole(String dbValue) {
        this.dbValue = dbValue;
    }

    public String dbValue() {
        return dbValue;
    }

    public static GenerationClaimRefRole fromDbValue(String value) {
        if (value == null) {
            throw new IllegalArgumentException("role 不能为 null");
        }
        for (GenerationClaimRefRole role : values()) {
            if (role.dbValue.equals(value)) {
                return role;
            }
        }
        throw new IllegalArgumentException("未知的引用角色：" + value);
    }
}
