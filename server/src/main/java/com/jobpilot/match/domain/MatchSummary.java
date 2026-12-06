package com.jobpilot.match.domain;

import java.util.List;

/**
 * 报告摘要（E.4-B）：把"分数"与"证据覆盖"拆开呈现所需的全部计数。
 *
 * <p>存在理由：E.4-A 只给一个 {@code scoreTotal} + 一个 {@code coverage}，
 * 用户很容易把"80 分"理解成"证据充分且我 80% 符合"，而实际上可能只有
 * 2 条要求被评估过。摘要把这两个事实并排摆出来。
 *
 * <p><b>全部字段由匹配明细实时派生</b>，不新增数据库列
 * （落库时写进 {@code reasons} 的 JSON 包，读回时重新计算一致性校验）。
 *
 * @param totalRequirements          职位要求总数
 * @param evaluatedRequirements      已评估数（= 五类判定中除"证据不足/冲突"之外的数量）
 * @param matchedCount               匹配数
 * @param partiallyMatchedCount      部分匹配数
 * @param notMatchedCount            明确不匹配数
 * @param insufficientEvidenceCount  证据不足数
 * @param conflictingEvidenceCount   证据冲突数
 * @param evidenceCoverage           证据覆盖率 = 已评估 / 总数
 * @param requiredCount              必需级别要求数
 * @param requiredSatisfiedCount     必需级别中"匹配"的数量
 */
public record MatchSummary(
        int totalRequirements,
        int evaluatedRequirements,
        int matchedCount,
        int partiallyMatchedCount,
        int notMatchedCount,
        int insufficientEvidenceCount,
        int conflictingEvidenceCount,
        double evidenceCoverage,
        int requiredCount,
        int requiredSatisfiedCount) {

    public MatchSummary {
        if (totalRequirements < 0 || evaluatedRequirements < 0) {
            throw new IllegalArgumentException("计数不能为负");
        }
        if (evaluatedRequirements > totalRequirements) {
            throw new IllegalArgumentException("已评估数不能超过总数");
        }
        int sum = matchedCount + partiallyMatchedCount + notMatchedCount
                + insufficientEvidenceCount + conflictingEvidenceCount;
        if (sum != totalRequirements) {
            throw new IllegalArgumentException(
                    "五类判定计数之和必须等于要求总数：sum=" + sum + ", total=" + totalRequirements);
        }
        if (evaluatedRequirements != matchedCount + partiallyMatchedCount + notMatchedCount) {
            throw new IllegalArgumentException("已评估数必须等于三类已评估判定之和");
        }
        if (evidenceCoverage < 0 || evidenceCoverage > 1) {
            throw new IllegalArgumentException("覆盖率必须在 [0,1] 内");
        }
        if (requiredSatisfiedCount > requiredCount) {
            throw new IllegalArgumentException("满足的必需数不能超过必需总数");
        }
    }

    /** 由逐条结果派生。 */
    public static MatchSummary from(List<RequirementMatch> results) {
        int matched = 0;
        int partially = 0;
        int notMatched = 0;
        int insufficient = 0;
        int conflicting = 0;
        int required = 0;
        int requiredSatisfied = 0;
        for (RequirementMatch result : results) {
            switch (result.verdict()) {
                case MATCHED -> matched++;
                case PARTIALLY_MATCHED -> partially++;
                case NOT_MATCHED -> notMatched++;
                case INSUFFICIENT_EVIDENCE -> insufficient++;
                case CONFLICTING_EVIDENCE -> conflicting++;
            }
            if (result.requirement().level() == RequirementLevel.REQUIRED) {
                required++;
                if (result.verdict() == MatchVerdict.MATCHED) {
                    requiredSatisfied++;
                }
            }
        }
        int total = results.size();
        int evaluated = matched + partially + notMatched;
        double coverage = total == 0 ? 0 : Math.round((double) evaluated / total * 10000.0) / 10000.0;
        return new MatchSummary(total, evaluated, matched, partially, notMatched,
                insufficient, conflicting, coverage, required, requiredSatisfied);
    }
}
