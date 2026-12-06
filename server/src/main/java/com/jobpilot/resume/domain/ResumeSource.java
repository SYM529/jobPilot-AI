package com.jobpilot.resume.domain;

/**
 * 简历版本来源（E.3-A）。
 *
 * <p><b>取值来自冻结设计</b>：{@code phase-d-database-design.md} §2.5 L224
 * 明确 {@code source(parse/user_edit/ai_tailored)}，{@code ddl-spec} §3.5 同步确认
 * （ENUM 三值【明确】）。本枚举与 DDL 取值逐字一致，不新增第四种。
 *
 * <p><b>语义边界</b>：{@link #PARSE} 只能由解析器结果产生；
 * {@link #USER_EDIT} 只能由用户提交产生——两者<b>永不混用</b>，
 * 人工修改不会被标成"解析结果"（提示词 §A6.7）。
 */
public enum ResumeSource {

    PARSE("parse"),

    USER_EDIT("user_edit"),

    AI_TAILORED("ai_tailored");

    private final String dbValue;

    ResumeSource(String dbValue) {
        this.dbValue = dbValue;
    }

    public String dbValue() {
        return dbValue;
    }

    /** 严格映射：未知库值抛异常（不静默转换）。 */
    public static ResumeSource fromDbValue(String value) {
        for (ResumeSource source : values()) {
            if (source.dbValue.equals(value)) {
                return source;
            }
        }
        throw new IllegalArgumentException("未知的 resume_versions.source 取值：" + value);
    }
}
