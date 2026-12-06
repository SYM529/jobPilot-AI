package com.jobpilot.match.parse;

import java.util.ArrayList;
import java.util.List;

import com.jobpilot.match.domain.JobRequirement;
import com.jobpilot.match.domain.RequirementCategory;
import com.jobpilot.match.domain.RequirementLevel;

/**
 * 要求提取器的**测试替身**（E.4-A）。
 *
 * <p>只用于服务/HTTP 层测试：按"片段"在 JD 中定位并生成要求，因此偏移天然与原文一致。
 * 真实提取器在 FastAPI（规则实现），跨服务调用的密钥与签名属 BLOCKED 项——
 * 这里是替身，不是"AI 已经跑通"的证据。
 */
public class StubRequirementExtractor implements RequirementExtractor {

    /** 一条要求片段。 */
    public record Spec(
            String snippet,
            RequirementCategory category,
            RequirementLevel level,
            List<String> keywords,
            Integer years,
            String education) {
    }

    private final List<Spec> specs;

    private String failureReason;

    public StubRequirementExtractor(List<Spec> specs) {
        this.specs = List.copyOf(specs);
    }

    /** 构造一个总是失败的替身（用于验证 fail-closed 映射）。 */
    public static StubRequirementExtractor failing(String reason) {
        StubRequirementExtractor extractor = new StubRequirementExtractor(List.of());
        extractor.failureReason = reason;
        return extractor;
    }

    @Override
    public RequirementExtractionResult extract(long userId, String jdText, String jobTitle) {
        if (failureReason != null) {
            return RequirementExtractionResult.failure(failureReason);
        }
        List<JobRequirement> requirements = new ArrayList<>();
        int index = 0;
        for (Spec spec : specs) {
            int start = jdText.indexOf(spec.snippet());
            if (start < 0) {
                return RequirementExtractionResult.failure("ai_offset_mismatch");
            }
            index++;
            requirements.add(new JobRequirement(
                    "req-" + String.format("%03d", index),
                    spec.category(),
                    spec.level(),
                    spec.snippet(),
                    spec.snippet(),
                    spec.keywords(),
                    spec.years(),
                    spec.education(),
                    start,
                    start + spec.snippet().length(),
                    false));
        }
        if (requirements.isEmpty()) {
            return RequirementExtractionResult.failure("no_requirements_extracted");
        }
        return RequirementExtractionResult.success(requirements, "stub-1");
    }
}
