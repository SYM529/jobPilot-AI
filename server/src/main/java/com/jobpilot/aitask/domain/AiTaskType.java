package com.jobpilot.aitask.domain;

/**
 * 异步任务类型（{@code ai_tasks.task_type}）。
 *
 * <p><b>Q-21 待决项的实现期候选</b>：冻结设计只写字段名、没有取值集。
 * 本实现把列定义为 {@code VARCHAR(64)}，当前只有一个业务取值
 * {@link #FACT_EXTRACTION}；新增任务类型时增加枚举值即可，不需要改列类型。
 * 该候选已登记在 V21 迁移注释中，等待用户最终裁决。
 */
public enum AiTaskType {

    /** 简历事实抽取（复用既有同步抽取逻辑；ai_tasks 只负责排队与重试）。 */
    FACT_EXTRACTION("fact_extraction");

    private final String dbValue;

    AiTaskType(String dbValue) {
        this.dbValue = dbValue;
    }

    public String dbValue() {
        return dbValue;
    }

    public static AiTaskType fromDbValue(String value) {
        if (value == null) {
            throw new IllegalArgumentException("ai_tasks.task_type 不能为 null");
        }
        for (AiTaskType type : values()) {
            if (type.dbValue.equals(value)) {
                return type;
            }
        }
        throw new IllegalArgumentException("未知的 ai_tasks.task_type：" + value);
    }
}
