package com.jobpilot.application.domain;

/**
 * 申请材料类型（{@code application_versions.kind}，冻结 ENUM 四值，不得增删）。
 *
 * <p>依据：phase-d-ddl-spec.md §3.13 —— resume / cover / greeting / reply。
 * approvals.content_type 与本枚举对齐（E.6-B 审批闭环前提）。
 */
public enum ApplicationVersionKind {

    /** 简历材料。 */
    RESUME("resume"),

    /** 求职信。 */
    COVER("cover"),

    /** 打招呼语。 */
    GREETING("greeting"),

    /** 回复。 */
    REPLY("reply");

    private final String dbValue;

    ApplicationVersionKind(String dbValue) {
        this.dbValue = dbValue;
    }

    public String dbValue() {
        return dbValue;
    }

    /** 严格解析：未知值抛异常（未知类型必须显式暴露）。 */
    public static ApplicationVersionKind fromDbValue(String value) {
        if (value == null) {
            throw new IllegalArgumentException("kind 不能为 null");
        }
        for (ApplicationVersionKind kind : values()) {
            if (kind.dbValue.equals(value)) {
                return kind;
            }
        }
        throw new IllegalArgumentException("未知的申请材料类型：" + value);
    }
}
