package com.jobpilot.claim.domain;

/**
 * 事实类型（{@code claims.claim_type}，依据 {@code phase-d-ddl-spec.md} §3.6 / claims-verifier L35）。
 *
 * <p>六个取值来自冻结设计的 ENUM，**不得增删**；数据库列是
 * {@code ENUM('skill','experience','education','project','achievement','certification')}，
 * 因此这里的 {@link #dbValue()} 必须与该 ENUM 逐字一致。
 */
public enum ClaimType {

    /** 技能。 */
    SKILL("skill"),

    /** 工作/项目经历。 */
    EXPERIENCE("experience"),

    /** 教育背景。 */
    EDUCATION("education"),

    /** 项目。 */
    PROJECT("project"),

    /** 成果（量化成绩、奖项等）。 */
    ACHIEVEMENT("achievement"),

    /** 证书。 */
    CERTIFICATION("certification");

    private final String dbValue;

    ClaimType(String dbValue) {
        this.dbValue = dbValue;
    }

    public String dbValue() {
        return dbValue;
    }

    /** 严格解析：未知值抛异常，不做大小写或空白容错（未知状态必须显式暴露）。 */
    public static ClaimType fromDbValue(String value) {
        if (value == null) {
            throw new IllegalArgumentException("claim_type 不能为 null");
        }
        for (ClaimType type : values()) {
            if (type.dbValue.equals(value)) {
                return type;
            }
        }
        throw new IllegalArgumentException("未知的 claim_type：" + value);
    }
}
