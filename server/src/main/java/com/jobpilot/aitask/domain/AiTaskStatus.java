package com.jobpilot.aitask.domain;

/**
 * 异步任务状态（{@code ai_tasks.status}，ddl-spec §3.16 冻结六值，不得增删）。
 *
 * <p>状态机（应用层保证，DB 无 CHECK）：
 * <pre>
 *   queued --领取--> running --成功--> completed / completed_with_errors
 *      ^               │
 *      └──可重试失败───┤
 *                      └──重试耗尽--> failed
 *   任意 active --主动中止--> interrupted（终态，不自动重试）
 * </pre>
 */
public enum AiTaskStatus {

    /** 等待被 worker 领取（可能带 next_retry_at 退避时间）。 */
    QUEUED("queued"),

    /** 正在执行（带 locked_by / lease_until / lease_generation）。 */
    RUNNING("running"),

    /** 成功终态。 */
    COMPLETED("completed"),

    /** 部分成功终态（批量任务单条失败不阻断整体，不重试）。 */
    COMPLETED_WITH_ERRORS("completed_with_errors"),

    /** 失败终态（重试耗尽或不可重试错误）。 */
    FAILED("failed"),

    /** 主动中止终态（永不自动重试）。 */
    INTERRUPTED("interrupted");

    private final String dbValue;

    AiTaskStatus(String dbValue) {
        this.dbValue = dbValue;
    }

    public String dbValue() {
        return dbValue;
    }

    /** 是否终态（终态不可被领取、不可自动复活）。 */
    public boolean terminal() {
        return this != QUEUED && this != RUNNING;
    }

    public static AiTaskStatus fromDbValue(String value) {
        if (value == null) {
            throw new IllegalArgumentException("ai_tasks.status 不能为 null");
        }
        for (AiTaskStatus status : values()) {
            if (status.dbValue.equals(value)) {
                return status;
            }
        }
        throw new IllegalArgumentException("未知的 ai_tasks.status：" + value);
    }
}
