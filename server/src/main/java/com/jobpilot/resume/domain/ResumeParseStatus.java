package com.jobpilot.resume.domain;

/**
 * 简历解析状态（E.3-A）。
 *
 * <p><b>状态来源声明</b>：冻结设计（{@code phase-d-database-design.md} §2.4）
 * 只写了字段名 {@code parse_status}，<b>未列取值</b>（{@code ddl-spec} §3.4 标为
 * 【待决】Q-09）。本枚举是**实现期候选值**，已在 E.3-A 未实现边界报告中登记，
 * 等待用户裁决后固化到 DDL（本阶段未生成迁移）。
 *
 * <p>取值语义：
 * <ul>
 *   <li>{@link #PENDING}：已接收，尚未得到解析结果；</li>
 *   <li>{@link #SUCCEEDED}：解析成功且已生成 {@code source=parse} 版本；</li>
 *   <li>{@link #FAILED}：解析失败（空文本/损坏/加密/解析器不可用），<b>不产生版本</b>。</li>
 * </ul>
 * 刻意不设 {@code PARSING}：第一期为同步解析，不存在可观察的中间态；
 * 引入异步任务（ai_tasks）时再扩展，避免出现"永远停在 parsing"的僵死状态。
 */
public enum ResumeParseStatus {

    PENDING("pending"),

    SUCCEEDED("succeeded"),

    FAILED("failed");

    private final String dbValue;

    ResumeParseStatus(String dbValue) {
        this.dbValue = dbValue;
    }

    public String dbValue() {
        return dbValue;
    }

    /** 严格映射：未知库值抛异常（不静默转换）。 */
    public static ResumeParseStatus fromDbValue(String value) {
        for (ResumeParseStatus status : values()) {
            if (status.dbValue.equals(value)) {
                return status;
            }
        }
        throw new IllegalArgumentException("未知的 parse_status 取值：" + value);
    }
}
