package com.jobpilot.job.domain;

/**
 * 字段来源类型（E.3-B，对应 {@code job_field_provenance.source_type}）。
 *
 * <p><b>取值来自冻结设计</b>：DB §2.7c L345 / ddl-spec §3.10 L438
 * 明确 {@code ENUM('platform','user_edit','ai_inferred')}。
 *
 * <p><b>本阶段的硬约束</b>：手动添加的职位，所有字段都是用户输入 ⇒
 * 只会写入 {@link #USER_EDIT}。<b>绝不</b>出现 {@link #PLATFORM}
 * （本阶段没有任何平台采集通道，写入 platform 等于虚构来源），也<b>不</b>写
 * {@link #AI_INFERRED}（本阶段不做 AI 推断字段）。
 */
public enum ProvenanceSourceType {

    PLATFORM("platform"),

    USER_EDIT("user_edit"),

    AI_INFERRED("ai_inferred");

    private final String dbValue;

    ProvenanceSourceType(String dbValue) {
        this.dbValue = dbValue;
    }

    public String dbValue() {
        return dbValue;
    }

    public static ProvenanceSourceType fromDbValue(String value) {
        for (ProvenanceSourceType type : values()) {
            if (type.dbValue.equals(value)) {
                return type;
            }
        }
        throw new IllegalArgumentException("未知的 source_type 取值：" + value);
    }
}
