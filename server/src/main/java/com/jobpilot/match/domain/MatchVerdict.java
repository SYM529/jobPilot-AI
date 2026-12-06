package com.jobpilot.match.domain;

/**
 * 匹配判定（E.4-A）。
 *
 * <p>五值的语义边界是本阶段最重要的设计约束——**"没找到证据"与"证据表明不具备"
 * 必须分开**：
 *
 * <ul>
 *   <li>{@link #MATCHED}：有充分证据支持满足（简历原文明确出现相关事实）；</li>
 *   <li>{@link #PARTIALLY_MATCHED}：只满足要求的一部分（多关键词要求仅命中部分、
 *       或年限接近但不足）；</li>
 *   <li>{@link #NOT_MATCHED}：存在**明确的相反证据**（如简历写明 2 年经验而要求 5 年、
 *       学历低于要求）——不是"没写"；</li>
 *   <li>{@link #INSUFFICIENT_EVIDENCE}：简历里没有可用证据，**不能据此判定用户不具备**；</li>
 *   <li>{@link #CONFLICTING_EVIDENCE}：简历内部对同一要求给出相互矛盾的陈述。</li>
 * </ul>
 *
 * <p>数据库列 {@code job_matches.verdict} 的取值在 DDL 规范中标注为【待决】Q-16；
 * 本枚举是**候选实现**，落库时写 {@link #dbValue()}，需人工裁决后才能视为冻结契约。
 */
public enum MatchVerdict {

    MATCHED("matched"),
    PARTIALLY_MATCHED("partially_matched"),
    NOT_MATCHED("not_matched"),
    INSUFFICIENT_EVIDENCE("insufficient_evidence"),
    CONFLICTING_EVIDENCE("conflicting_evidence");

    private final String dbValue;

    MatchVerdict(String dbValue) {
        this.dbValue = dbValue;
    }

    public String dbValue() {
        return dbValue;
    }

    /** 是否计入"已评级"（决定维度分母）。 */
    public boolean isRated() {
        return this == MATCHED || this == PARTIALLY_MATCHED || this == NOT_MATCHED;
    }

    /** 单条判定的得分贡献（0-1）；未评级项不参与分母。 */
    public double contribution() {
        return switch (this) {
            case MATCHED -> 1.0;
            case PARTIALLY_MATCHED -> 0.5;
            case NOT_MATCHED -> 0.0;
            case INSUFFICIENT_EVIDENCE, CONFLICTING_EVIDENCE -> 0.0;
        };
    }

    public static MatchVerdict fromDbValue(String value) {
        if (value == null) {
            throw new IllegalArgumentException("verdict 不能为 null");
        }
        for (MatchVerdict verdict : values()) {
            if (verdict.dbValue.equals(value)) {
                return verdict;
            }
        }
        throw new IllegalArgumentException("未知的 verdict：" + value);
    }
}
