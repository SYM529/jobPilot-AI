package com.jobpilot.job.domain;

/**
 * 职位生命周期状态（E.3-B）。
 *
 * <p><b>取值来自冻结设计</b>：{@code phase-d-database-design.md} §2.9 L366 /
 * {@code ddl-spec} §3.9 L410 明确 {@code lifecycle_status ENUM('active','closed','unknown')}。
 * 本枚举与 DDL 逐字一致；<b>不</b>引入复杂状态机（第一阶段只做用户手动维护的三种状态）。
 */
public enum JobLifecycleStatus {

    ACTIVE("active"),

    CLOSED("closed"),

    UNKNOWN("unknown");

    private final String dbValue;

    JobLifecycleStatus(String dbValue) {
        this.dbValue = dbValue;
    }

    public String dbValue() {
        return dbValue;
    }

    /** 严格映射：未知库值抛异常（不静默转换）。 */
    public static JobLifecycleStatus fromDbValue(String value) {
        for (JobLifecycleStatus status : values()) {
            if (status.dbValue.equals(value)) {
                return status;
            }
        }
        throw new IllegalArgumentException("未知的 lifecycle_status 取值：" + value);
    }
}
