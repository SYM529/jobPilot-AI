package com.jobpilot.application.domain;

/**
 * 申请状态（{@code applications.status}，冻结设计 ENUM 7 值，不得增删）。
 *
 * <p>依据：phase-d-ddl-spec.md §3.12 / DB L384 显式七值。
 * <b>申请状态 ≠ 投递完成状态</b>：completed 只表示投递闭环完成，
 * 与自动投递能力无关（自动投递在 E.6-A 之后且需单独审批）。
 */
public enum ApplicationStatus {

    /** 草稿（材料准备中，未投递）。 */
    DRAFTED("drafted"),

    /** 已复核。 */
    REVIEWED("reviewed"),

    /** 已批准。 */
    APPROVED("approved"),

    /** 需要用户操作。 */
    USER_ACTION_REQUIRED("user_action_required"),

    /** 已完成。 */
    COMPLETED("completed"),

    /** 失败。 */
    FAILED("failed"),

    /** 已撤回。 */
    WITHDRAWN("withdrawn");

    private final String dbValue;

    ApplicationStatus(String dbValue) {
        this.dbValue = dbValue;
    }

    public String dbValue() {
        return dbValue;
    }

    /** 严格解析：未知值抛异常，不做容错（未知状态必须显式暴露）。 */
    public static ApplicationStatus fromDbValue(String value) {
        if (value == null) {
            throw new IllegalArgumentException("status 不能为 null");
        }
        for (ApplicationStatus status : values()) {
            if (status.dbValue.equals(value)) {
                return status;
            }
        }
        throw new IllegalArgumentException("未知的申请状态：" + value);
    }
}
