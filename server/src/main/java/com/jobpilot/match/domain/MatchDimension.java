package com.jobpilot.match.domain;

/**
 * 评分维度（E.4-A）。
 *
 * <p>维度与 {@link RequirementCategory} 的映射由 {@link #of(RequirementCategory)} 集中定义：
 * {@code OTHER}（无法归类的条件）并入职责维度，避免出现"权重存在但永不计分"的空维度。
 *
 * <p><b>权重不是冻结业务规则</b>：见 {@link MatchWeights}，默认值标注为 MVP 暂定，
 * 待人工裁决（报告 §待裁决）。
 */
public enum MatchDimension {

    SKILLS("skills"),
    EXPERIENCE("experience"),
    EDUCATION("education"),
    LOCATION("location"),
    RESPONSIBILITY("responsibility"),

    /** 证据覆盖维度：有多少要求能落到简历原文证据上（不是"用户能力"评分）。 */
    EVIDENCE_QUALITY("evidence_quality");

    private final String apiValue;

    MatchDimension(String apiValue) {
        this.apiValue = apiValue;
    }

    public String apiValue() {
        return apiValue;
    }

    public static MatchDimension of(RequirementCategory category) {
        return switch (category) {
            case SKILL -> SKILLS;
            case EXPERIENCE -> EXPERIENCE;
            case EDUCATION -> EDUCATION;
            case LOCATION -> LOCATION;
            case RESPONSIBILITY, OTHER -> RESPONSIBILITY;
        };
    }
}
