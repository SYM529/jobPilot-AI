package com.jobpilot.match.domain;

import java.util.List;
import java.util.Objects;

/**
 * 单条职位要求（E.4-A）。
 *
 * <p>由 AI 服务（FastAPI）的确定性规则提取器产出，Spring 侧只做**校验**与使用，
 * 不重新解释。{@code rawText} 必须是 JD 原文的逐字片段，
 * {@code startOffset}/{@code endOffset} 指向 {@code jobs.jd_text} 中的区间。
 *
 * <p>{@code uncertain=true} 表示提取器自己也不确定该行的归类（例如"团队氛围好"）：
 * 这类要求不参与打分，只作为"未能结构化"的提示呈现。
 *
 * @param requirementId  提取器分配的稳定标识（如 {@code req-003}）
 * @param category       类别
 * @param level          级别（必需/优先/未声明）
 * @param rawText        原文片段（逐字）
 * @param normalizedText 归一文本（折叠空白，仅用于展示与匹配）
 * @param keywords       规范化的技能/地名关键词（由提取器给出）
 * @param yearsRequired  要求年限（仅 experience 类）
 * @param educationLevel 要求学历（仅 education 类）
 * @param startOffset    JD 原文起始偏移
 * @param endOffset      JD 原文结束偏移
 * @param uncertain      提取器是否不确定
 */
public record JobRequirement(
        String requirementId,
        RequirementCategory category,
        RequirementLevel level,
        String rawText,
        String normalizedText,
        List<String> keywords,
        Integer yearsRequired,
        String educationLevel,
        int startOffset,
        int endOffset,
        boolean uncertain) {

    public JobRequirement {
        Objects.requireNonNull(requirementId, "requirementId 不能为 null");
        Objects.requireNonNull(category, "category 不能为 null");
        Objects.requireNonNull(level, "level 不能为 null");
        Objects.requireNonNull(rawText, "rawText 不能为 null");
        Objects.requireNonNull(normalizedText, "normalizedText 不能为 null");
        keywords = keywords == null ? List.of() : List.copyOf(keywords);
        if (rawText.isBlank()) {
            throw new IllegalArgumentException("要求原文不能为空白");
        }
        if (startOffset < 0 || endOffset < startOffset) {
            throw new IllegalArgumentException("要求偏移非法");
        }
        if (endOffset - startOffset != rawText.length()) {
            throw new IllegalArgumentException(
                    "要求偏移与原文长度不一致：requirementId=" + requirementId);
        }
    }
}
