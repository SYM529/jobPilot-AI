package com.jobpilot.match.domain;

import java.util.Objects;

/**
 * 维度得分（E.4-A）。
 *
 * <p><b>分母只含"已评级"条目</b>（{@code matched + partially_matched + not_matched}）：
 * 证据不足与证据冲突的条目**不进入分母**，而是通过 {@code evidenceGapCount}
 * 与报告整体覆盖率单独暴露。这是为了满足"不得因为缺证据就认定用户不具备能力"，
 * 同时又不让覆盖率被悄悄藏起来。
 *
 * @param dimension        维度
 * @param score            维度得分（0-1）；无已评级条目时为 {@code null}
 * @param weight           权重（MVP 暂定，见 {@link MatchWeights}）
 * @param ratedCount       进入分母的条目数
 * @param totalCount       该维度要求总数
 * @param matched          各判定计数
 * @param partiallyMatched 各判定计数
 * @param notMatched       各判定计数
 * @param insufficient     evidence 不足计数
 * @param conflicting      证据冲突计数
 */
public record DimensionScore(
        MatchDimension dimension,
        Double score,
        double weight,
        int ratedCount,
        int totalCount,
        int matched,
        int partiallyMatched,
        int notMatched,
        int insufficient,
        int conflicting) {

    public DimensionScore {
        Objects.requireNonNull(dimension, "dimension 不能为 null");
        if (weight < 0 || weight > 1) {
            throw new IllegalArgumentException("权重必须在 [0,1] 内");
        }
        if (ratedCount < 0 || totalCount < 0) {
            throw new IllegalArgumentException("计数不能为负");
        }
        if (ratedCount > totalCount) {
            throw new IllegalArgumentException("已评级数不能超过总数");
        }
        if (score != null && (score < 0 || score > 1)) {
            throw new IllegalArgumentException("维度得分必须在 [0,1] 内");
        }
        if (ratedCount != matched + partiallyMatched + notMatched) {
            throw new IllegalArgumentException("已评级数必须等于三个已评级判定的计数之和");
        }
        if (totalCount != ratedCount + insufficient + conflicting) {
            throw new IllegalArgumentException("总数必须等于已评级 + 证据不足 + 证据冲突");
        }
    }

    /** 证据缺口数（未进入分母的条目）。 */
    public int evidenceGapCount() {
        return insufficient + conflicting;
    }
}
