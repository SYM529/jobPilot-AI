package com.jobpilot.match.domain;

/**
 * 职位要求的级别（E.4-A）。
 *
 * <p>三值是**下限**而非完备语义：{@link #UNSPECIFIED} 用于"JD 没有明确说必需还是优先"，
 * 例如职责条目。匹配报告必须如实呈现这一区分——把未声明的条件当成必需，
 * 会让用户误以为被硬性淘汰。
 */
public enum RequirementLevel {

    /** 明确必需（任职要求 / 硬性条件）。 */
    REQUIRED("required"),

    /** 明确优先（加分项 / nice to have）。 */
    PREFERRED("preferred"),

    /** JD 未声明级别（如职责条目）。 */
    UNSPECIFIED("unspecified");

    private final String apiValue;

    RequirementLevel(String apiValue) {
        this.apiValue = apiValue;
    }

    public String apiValue() {
        return apiValue;
    }

    public static RequirementLevel fromApiValue(String value) {
        if (value == null) {
            throw new IllegalArgumentException("level 不能为 null");
        }
        for (RequirementLevel level : values()) {
            if (level.apiValue.equals(value)) {
                return level;
            }
        }
        throw new IllegalArgumentException("未知的 level：" + value);
    }
}
