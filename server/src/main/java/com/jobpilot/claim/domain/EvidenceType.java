package com.jobpilot.claim.domain;

/**
 * 证据类型（{@code claim_evidence.evidence_type}，ddl-spec §3.7）。
 *
 * <p>每个类型都有一套<b>强制</b>的配套字段（由 {@link ClaimEvidence} 构造器与
 * 数据库 CHECK 双重保证）：
 * <table border="1">
 *   <caption>类型 → 必填/禁止字段</caption>
 *   <tr><th>类型</th><th>resume_version_id</th><th>locator</th><th>confirmation_log_id</th><th>其它</th></tr>
 *   <tr><td>resume_excerpt</td><td><b>必填</b></td><td><b>必填</b></td><td><b>必须为 NULL</b></td>
 *       <td>证据可信度来自原文，无需"确认动作"</td></tr>
 *   <tr><td>user_statement</td><td><b>必须为 NULL</b></td><td>不需</td><td><b>必填</b></td>
 *       <td>statement_source 必填</td></tr>
 *   <tr><td>supporting_doc</td><td>可空</td><td>不需</td><td>可空</td><td>doc_key 必填</td></tr>
 * </table>
 */
public enum EvidenceType {

    /** 简历原文逐字摘录。 */
    RESUME_EXCERPT("resume_excerpt"),

    /** 用户陈述原文（确认后才允许落行）。 */
    USER_STATEMENT("user_statement"),

    /** 证明材料（附件）。 */
    SUPPORTING_DOC("supporting_doc");

    private final String dbValue;

    EvidenceType(String dbValue) {
        this.dbValue = dbValue;
    }

    public String dbValue() {
        return dbValue;
    }

    public static EvidenceType fromDbValue(String value) {
        if (value == null) {
            throw new IllegalArgumentException("evidence_type 不能为 null");
        }
        for (EvidenceType type : values()) {
            if (type.dbValue.equals(value)) {
                return type;
            }
        }
        throw new IllegalArgumentException("未知的 evidence_type：" + value);
    }
}
