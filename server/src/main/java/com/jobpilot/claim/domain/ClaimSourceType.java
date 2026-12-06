package com.jobpilot.claim.domain;

/**
 * 事实来源（{@code claims.source_type}，ddl-spec §3.6）。
 *
 * <p>三个取值的业务含义差别很大，**不允许混淆**：
 * <ul>
 *   <li>{@link #RESUME_PARSED} —— 从简历原文解析得到，证据是简历逐字片段；</li>
 *   <li>{@link #USER_PROVIDED} —— 用户自己填写/修改的陈述，需要用户确认才成立；</li>
 *   <li>{@link #AI_EXTRACTED} —— 模型推断出来的，<b>默认 needs_review</b>，
 *       永远不得直接当成用户确认的事实。</li>
 * </ul>
 */
public enum ClaimSourceType {

    /** 简历解析。 */
    RESUME_PARSED("resume_parsed"),

    /** 用户提供（含用户修改产生的新版本）。 */
    USER_PROVIDED("user_provided"),

    /** AI 抽取（推断性，必须人工确认）。 */
    AI_EXTRACTED("ai_extracted");

    private final String dbValue;

    ClaimSourceType(String dbValue) {
        this.dbValue = dbValue;
    }

    public String dbValue() {
        return dbValue;
    }

    public static ClaimSourceType fromDbValue(String value) {
        if (value == null) {
            throw new IllegalArgumentException("source_type 不能为 null");
        }
        for (ClaimSourceType type : values()) {
            if (type.dbValue.equals(value)) {
                return type;
            }
        }
        throw new IllegalArgumentException("未知的 source_type：" + value);
    }

    /** 是否必须经过人工确认才能成立（AI 抽取与用户陈述都需要）。 */
    public boolean requiresHumanConfirmation() {
        return this == USER_PROVIDED || this == AI_EXTRACTED;
    }
}
