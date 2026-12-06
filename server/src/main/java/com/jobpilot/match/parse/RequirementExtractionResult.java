package com.jobpilot.match.parse;

import com.jobpilot.match.domain.JobRequirement;

import java.util.List;

/**
 * 职位要求提取结果（E.4-A）。
 *
 * <p>用"成功/失败"二分而不是"可能空的列表"：空列表与"提取失败"必须区分，
 * 否则报告会变成"没有任何要求 → 0 分"，误导用户。
 *
 * @param requirements     提取结果（成功时非空）
 * @param extractorVersion 提取器版本（成功时非 null）
 * @param failureReason    失败原因码（成功时为 null）
 */
public record RequirementExtractionResult(
        List<JobRequirement> requirements,
        String extractorVersion,
        String failureReason) {

    public RequirementExtractionResult {
        requirements = requirements == null ? List.of() : List.copyOf(requirements);
    }

    public static RequirementExtractionResult success(List<JobRequirement> items, String version) {
        return new RequirementExtractionResult(items, version, null);
    }

    public static RequirementExtractionResult failure(String reason) {
        return new RequirementExtractionResult(List.of(), null, reason);
    }

    public boolean succeeded() {
        return failureReason == null;
    }
}
