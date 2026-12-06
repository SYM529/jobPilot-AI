package com.jobpilot.match.service;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Instant;
import java.util.List;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import tools.jackson.databind.json.JsonMapper;

import com.jobpilot.match.api.MatchViews;
import com.jobpilot.match.domain.JobMatch;
import com.jobpilot.match.domain.JobRequirement;
import com.jobpilot.match.domain.MatchReport;
import com.jobpilot.match.domain.MatchVerdict;
import com.jobpilot.match.domain.MatchWeights;
import com.jobpilot.match.domain.RequirementCategory;
import com.jobpilot.match.domain.RequirementLevel;
import com.jobpilot.match.engine.MatchingEngine;
import com.jobpilot.match.fact.ResumeEvidenceBundle;

/**
 * 报告编解码测试（E.4-A）。
 *
 * <p>重点：**写入 JSON 列的形状与读出重建的形状必须一致**——
 * 这是"报告可追溯"的技术前提（历史报告只能靠库里那几个 JSON 列重建）。
 */
class MatchReportCodecTest {

    private static final String JD = """
            任职要求：
            1. 熟悉 Java 与 Spring Boot
            2. 5 年以上后端开发经验
            """;

    private static final String RESUME = "6 年 Java 后端开发经验，熟悉 Spring Boot";

    private final MatchReportCodec codec = new MatchReportCodec(JsonMapper.builder().build());

    @Test
    @DisplayName("编码后四段 JSON 各自承载维度、解释、缺口与硬门槛")
    void encodeProducesFourParts() {
        MatchReport report = report();
        MatchReportCodec.Parts parts = codec.encode(report);

        assertThat(parts.dimScores()).contains("skills").contains("evidence_quality");
        assertThat(parts.reasons()).contains("reportVersion").contains("requirements")
                .contains("recommendations");
        assertThat(parts.gaps()).startsWith("[");
        assertThat(parts.hardGates()).startsWith("[");
    }

    @Test
    @DisplayName("解码重建：总分/结论/逐条证据与原始报告一致")
    void decodeRoundTrips() {
        MatchReport report = report();
        MatchReportCodec.Parts parts = codec.encode(report);
        JobMatch row = new JobMatch(1, 7, 5, 1, 11,
                report.scoreTotal(), report.overallVerdict(),
                parts.dimScores(), parts.reasons(), parts.gaps(), parts.hardGates(),
                report.modelVersion(), report.weightConfigVersion(),
                Instant.parse("2026-11-27T12:00:00Z"));

        MatchViews.Report decoded = codec.decode(row);

        assertThat(decoded.scoreTotal()).isEqualTo(report.scoreTotal());
        assertThat(decoded.overallVerdict()).isEqualTo(report.overallVerdict().dbValue());
        assertThat(decoded.coverage()).isEqualTo(report.coverage());
        assertThat(decoded.requirements()).hasSize(report.requirements().size());
        assertThat(decoded.requirements().get(0).evidence().get(0).text())
                .isEqualTo(report.requirements().get(0).evidence().get(0).text());
        assertThat(decoded.dimensions()).hasSize(report.dimensions().size());
        assertThat(decoded.resumeVersionId()).isEqualTo(11L);
        assertThat(decoded.evidenceSource()).isEqualTo("resume_text");
    }

    @Test
    @DisplayName("摘要随报告一起落库并读回（分数之外的事实不会被丢掉）")
    void summaryRoundTrips() {
        MatchReport report = report();
        MatchReportCodec.Parts parts = codec.encode(report);
        JobMatch row = new JobMatch(1, 7, 5, 1, 11, report.scoreTotal(), report.overallVerdict(),
                parts.dimScores(), parts.reasons(), parts.gaps(), parts.hardGates(),
                report.modelVersion(), report.weightConfigVersion(),
                Instant.parse("2026-11-27T12:00:00Z"));

        MatchViews.Report decoded = codec.decode(row);

        assertThat(decoded.summary().totalRequirements()).isEqualTo(report.summary().totalRequirements());
        assertThat(decoded.summary().evaluatedRequirements())
                .isEqualTo(report.summary().evaluatedRequirements());
        assertThat(decoded.summary().evidenceCoverage())
                .isEqualTo(report.summary().evidenceCoverage());
    }

    @Test
    @DisplayName("无法计算分数时：读回仍是 null，不会把数据库占位列的 0 当成 0 分")
    void decodeKeepsNullScore() {
        MatchReport report = noEvaluableReport();
        MatchReportCodec.Parts parts = codec.encode(report);
        // Q-15 已批准列可空：无法计算时落库就是 NULL（不再写 0.000 占位）。
        // 这里仍用 0.000 构造，是为了证明"解码以 reasons 里的 envelope 为准，不读该列"。
        JobMatch row = new JobMatch(1, 7, 5, 1, 11, new java.math.BigDecimal("0.000"),
                report.overallVerdict(),
                parts.dimScores(), parts.reasons(), parts.gaps(), parts.hardGates(),
                report.modelVersion(), report.weightConfigVersion(),
                Instant.parse("2026-11-27T12:00:00Z"));

        MatchViews.Report decoded = codec.decode(row);

        assertThat(decoded.scoreTotal()).isNull();
        assertThat(decoded.summary().evaluatedRequirements()).isZero();
        assertThat(decoded.overallVerdict()).isEqualTo("insufficient_evidence");
    }

    @Test
    @DisplayName("硬门槛只收必需级别且不满足/冲突的条目")
    void hardGatesOnlyIncludeFailingRequiredItems() {
        MatchReport report = report();
        MatchReportCodec.Parts parts = codec.encode(report);

        boolean hasRequiredFailure = report.requirements().stream()
                .anyMatch(item -> item.requirement().level() == RequirementLevel.REQUIRED
                        && (item.verdict() == MatchVerdict.NOT_MATCHED
                        || item.verdict() == MatchVerdict.CONFLICTING_EVIDENCE));
        if (hasRequiredFailure) {
            assertThat(parts.hardGates()).contains("requirementId").contains("verdict");
        } else {
            assertThat(parts.hardGates()).isEqualTo("[]");
        }
    }

    @Test
    @DisplayName("损坏 JSON：解码抛异常，不返回空报告（避免把数据损坏当无结果）")
    void decodeBrokenJsonThrows() {
        JobMatch broken = new JobMatch(1, 7, 5, 1, 11, new java.math.BigDecimal("50.000"), MatchVerdict.MATCHED,
                "not-json", "{}", "[]", "[]", "rules-mvp-1", "mvp-1",
                Instant.parse("2026-11-27T12:00:00Z"));

        org.assertj.core.api.Assertions.assertThatThrownBy(() -> codec.decode(broken))
                .isInstanceOf(RuntimeException.class);
    }

    private MatchReport report() {
        MatchingEngine engine = new MatchingEngine(MatchWeights.mvpDefault());
        return engine.evaluate(new MatchingEngine.MatchContext(
                1, 11, 1, 5, Instant.parse("2026-11-27T00:00:00Z"), "c".repeat(64),
                ResumeEvidenceBundle.of(1, 11, 1, RESUME),
                List.of(requirement("熟悉 Java 与 Spring Boot", RequirementCategory.SKILL,
                                List.of("java", "spring boot"), null),
                        requirement("5 年以上后端开发经验", RequirementCategory.EXPERIENCE,
                                List.of(), 5))));
    }

    /** 全部证据不足 → 分数为 null。 */
    private MatchReport noEvaluableReport() {
        MatchingEngine engine = new MatchingEngine(MatchWeights.mvpDefault());
        return engine.evaluate(new MatchingEngine.MatchContext(
                1, 11, 1, 5, Instant.parse("2026-11-27T00:00:00Z"), "c".repeat(64),
                ResumeEvidenceBundle.of(1, 11, 1, "会写一点 Python 脚本"),
                List.of(requirement("熟悉 Java 与 Spring Boot", RequirementCategory.SKILL,
                        List.of("kubernetes"), null))));
    }

    private static JobRequirement requirement(
            String snippet, RequirementCategory category, List<String> keywords, Integer years) {
        int start = JD.indexOf(snippet);
        return new JobRequirement("req-001", category, RequirementLevel.REQUIRED, snippet, snippet,
                keywords, years, null, start, start + snippet.length(), false);
    }
}
