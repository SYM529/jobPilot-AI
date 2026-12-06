package com.jobpilot.claim.domain;

/**
 * 用户陈述的来源渠道（{@code claim_evidence.statement_source}，ddl-spec §3.7）。
 *
 * <p>设计明确「去掉 {@code confirmation_chat}」（D.2.1 问题6），因此<b>只有三值</b>，
 * 不擅自新增"AI 对话""系统推断"之类渠道。
 */
public enum StatementSource {

    /** 引导流程（onboarding）填写。 */
    ONBOARDING("onboarding"),

    /** 用户手动编辑资料时给出。 */
    MANUAL_EDIT("manual_edit"),

    /** 从待确认队列（review_queue）里确认的陈述。 */
    REVIEW_QUEUE("review_queue");

    private final String dbValue;

    StatementSource(String dbValue) {
        this.dbValue = dbValue;
    }

    public String dbValue() {
        return dbValue;
    }

    public static StatementSource fromDbValue(String value) {
        if (value == null) {
            throw new IllegalArgumentException("statement_source 不能为 null");
        }
        for (StatementSource source : values()) {
            if (source.dbValue.equals(value)) {
                return source;
            }
        }
        throw new IllegalArgumentException("未知的 statement_source：" + value);
    }
}
