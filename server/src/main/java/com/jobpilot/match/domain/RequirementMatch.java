package com.jobpilot.match.domain;

import java.util.List;
import java.util.Objects;

/**
 * 单条要求的匹配结果（E.4-A）。
 *
 * <p>每个职位要求都必须有一条独立结果——报告里不允许出现"只有总分没有明细"的情况。
 * 解释文本（{@code explanation}）由确定性规则生成，包含判定依据（命中了哪些关键词、
 * 依据哪一行原文、为什么是证据不足），因此用户能自行复核。
 *
 * @param requirement     原始要求
 * @param dimension       计入的评分维度
 * @param verdict         判定
 * @param explanation     面向用户的解释（不含内部类名/堆栈/密钥）
 * @param reasonCode      机器可读的原因码（便于统计与测试断言）
 * @param matchedKeywords 命中的关键词
 * @param missingKeywords 要求中提到但未在简历中找到的关键词
 * @param evidence        支撑证据（逐字原文片段；证据不足时为空）
 */
public record RequirementMatch(
        JobRequirement requirement,
        MatchDimension dimension,
        MatchVerdict verdict,
        String explanation,
        String reasonCode,
        List<String> matchedKeywords,
        List<String> missingKeywords,
        List<EvidenceExcerpt> evidence) {

    public RequirementMatch {
        Objects.requireNonNull(requirement, "requirement 不能为 null");
        Objects.requireNonNull(dimension, "dimension 不能为 null");
        Objects.requireNonNull(verdict, "verdict 不能为 null");
        Objects.requireNonNull(explanation, "explanation 不能为 null");
        Objects.requireNonNull(reasonCode, "reasonCode 不能为 null");
        matchedKeywords = matchedKeywords == null ? List.of() : List.copyOf(matchedKeywords);
        missingKeywords = missingKeywords == null ? List.of() : List.copyOf(missingKeywords);
        evidence = evidence == null ? List.of() : List.copyOf(evidence);
        if (verdict != MatchVerdict.INSUFFICIENT_EVIDENCE && evidence.isEmpty()
                && verdict != MatchVerdict.NOT_MATCHED) {
            // 除"证据不足"与"明确不满足"外，判定为已匹配/部分匹配/冲突时必须有证据可指
            throw new IllegalArgumentException(
                    "判定 " + verdict + " 必须携带证据：requirementId=" + requirement.requirementId());
        }
    }
}
