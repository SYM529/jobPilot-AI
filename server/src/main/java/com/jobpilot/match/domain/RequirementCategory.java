package com.jobpilot.match.domain;

/**
 * 职位要求类别（E.4-A）。
 *
 * <p>取值与 AI 服务（FastAPI）要求提取响应中的 {@code category} 一一对应，
 * 由 {@link #fromApiValue} 严格解析：未知值直接抛异常，不做大小写/空白容错
 * （与 {@code UserStatus}/{@code ResumeParseStatus} 的既有约定一致）。
 */
public enum RequirementCategory {

    /** 技能要求（语言/框架/中间件/工具）。 */
    SKILL("skill"),

    /** 工作经验年限。 */
    EXPERIENCE("experience"),

    /** 学历要求。 */
    EDUCATION("education"),

    /** 工作地点。 */
    LOCATION("location"),

    /** 工作职责。 */
    RESPONSIBILITY("responsibility"),

    /** 无法归类的其他条件（可能是公司福利、软性描述等）。 */
    OTHER("other");

    private final String apiValue;

    RequirementCategory(String apiValue) {
        this.apiValue = apiValue;
    }

    public String apiValue() {
        return apiValue;
    }

    /**
     * 严格解析。
     *
     * @throws IllegalArgumentException 值为 null 或未定义
     */
    public static RequirementCategory fromApiValue(String value) {
        if (value == null) {
            throw new IllegalArgumentException("category 不能为 null");
        }
        for (RequirementCategory category : values()) {
            if (category.apiValue.equals(value)) {
                return category;
            }
        }
        throw new IllegalArgumentException("未知的 category：" + value);
    }
}
