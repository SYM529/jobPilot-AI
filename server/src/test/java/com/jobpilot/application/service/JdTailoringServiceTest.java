package com.jobpilot.application.service;

import static org.assertj.core.api.Assertions.assertThat;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import com.jobpilot.claim.domain.Claim;
import com.jobpilot.claim.domain.ClaimSourceType;
import com.jobpilot.claim.domain.ClaimType;
import com.jobpilot.claim.domain.ClaimVerificationStatus;
import com.jobpilot.claim.service.ClaimService;
import com.jobpilot.match.api.MatchViews;

/**
 * JD 定向优化服务测试（安全三件套：重排 / 标注 / 摘要）。
 *
 * <p>核心不变量：事实原文逐字保留、只重排不改写；命中信息完全来自既有报告，
 * 无 claimId 的证据不参与标注（不猜测命中）。
 */
class JdTailoringServiceTest {

    private final JdTailoringService service = new JdTailoringService();

    private static ClaimService.AdmittedFact fact(long id, String claimId, String text) {
        Claim claim = new Claim(
                id, 7L, "cf_" + claimId, claimId, 1, ClaimType.SKILL, text,
                "a".repeat(64), ClaimSourceType.RESUME_PARSED,
                ClaimVerificationStatus.VERIFIED, null, null,
                Instant.parse("2026-01-01T00:00:00Z"), Instant.parse("2026-01-01T00:00:00Z"), null);
        return new ClaimService.AdmittedFact(claim, List.of());
    }

    private static MatchViews.Evidence evidence(String claimId, String text) {
        return new MatchViews.Evidence(
                "claim_evidence", text, null, null, claimId, "cf_" + claimId,
                "ev_" + claimId, "verified", 1, "resume_parsed");
    }

    private static MatchViews.Requirement requirement(
            String id, List<String> keywords, List<MatchViews.Evidence> evidence) {
        return new MatchViews.Requirement(id, "skill", "required", "raw " + id,
                "raw " + id, "matched", "说明", "MATCHED", keywords, List.of(), evidence);
    }

    private static MatchViews.Report report(List<MatchViews.Requirement> requirements,
            List<String> gaps) {
        MatchViews.ReportSummary summary = new MatchViews.ReportSummary(
                requirements.size(), requirements.size(), requirements.size(), 0, 0, 0, 0,
                1.0, 0, 0);
        return new MatchViews.Report(
                "1", 1L, 1L, 1, 1L, "2026-01-01T00:00:00Z", "hash", "w1", "m1",
                new BigDecimal("85.000"), "matched", 1.0, summary, List.of(),
                requirements, gaps, List.of(), "claim_backed");
    }

    @Test
    @DisplayName("命中事实按命中要求数降序前置；未命中的保持相对顺序置后")
    void reordersHitFactsFirst() {
        List<ClaimService.AdmittedFact> facts = List.of(
                fact(1, "c_none", "熟悉 Python"),
                fact(2, "c_java", "熟悉 Java 和 Spring Boot"),
                fact(3, "c_one", "熟悉 Docker"));
        MatchViews.Report report = report(List.of(
                requirement("req-1", List.of("Java", "Spring Boot"),
                        List.of(evidence("c_java", "熟悉 Java 和 Spring Boot"))),
                requirement("req-2", List.of("Docker"), List.of(evidence("c_one", "熟悉 Docker")))
        ), List.of());

        JdTailoringService.Tailoring out = service.tailor(report, facts);

        assertThat(out.orderedClaimIds()).containsExactly("c_java", "c_one", "c_none");
        assertThat(out.annotations()).containsKeys("c_java", "c_one")
                .doesNotContainKey("c_none");
    }

    @Test
    @DisplayName("同一事实命中多条要求时合并关键词与要求 ID（去重）")
    void mergesAnnotationsForSameClaim() {
        List<ClaimService.AdmittedFact> facts = List.of(fact(1, "c_java", "熟悉 Java"));
        MatchViews.Report report = report(List.of(
                requirement("req-1", List.of("Java"), List.of(evidence("c_java", "熟悉 Java"))),
                requirement("req-2", List.of("Java", "JVM"),
                        List.of(evidence("c_java", "熟悉 Java")))
        ), List.of());

        JdTailoringService.Tailoring out = service.tailor(report, facts);

        JdTailoringService.HitAnnotation ann = out.annotations().get("c_java");
        assertThat(ann.requirementIds()).containsExactly("req-1", "req-2");
        assertThat(ann.matchedKeywords()).containsExactly("Java", "JVM");
    }

    @Test
    @DisplayName("无 claimId 的简历摘录证据不产生命中标注（不猜测）")
    void ignoresEvidenceWithoutClaimId() {
        List<ClaimService.AdmittedFact> facts = List.of(fact(1, "c_java", "熟悉 Java"));
        MatchViews.Evidence resumeExcerpt = new MatchViews.Evidence(
                "resume_excerpt", "熟悉 Java", 0, 4, null, null, null, null, null, null);
        MatchViews.Report report = report(
                List.of(requirement("req-1", List.of("Java"), List.of(resumeExcerpt))), List.of());

        JdTailoringService.Tailoring out = service.tailor(report, facts);

        assertThat(out.annotations()).isEmpty();
        assertThat(out.orderedClaimIds()).containsExactly("c_java"); // 原序
    }

    @Test
    @DisplayName("无报告时保持原序并给出如实说明（不伪造命中）")
    void noReportKeepsOriginalOrder() {
        List<ClaimService.AdmittedFact> facts = List.of(
                fact(1, "c_a", "A"), fact(2, "c_b", "B"));

        JdTailoringService.Tailoring out = service.tailor(null, facts);

        assertThat(out.orderedClaimIds()).containsExactly("c_a", "c_b");
        assertThat(out.annotations()).isEmpty();
        assertThat(out.summaryBlock()).contains("未附带匹配报告");
    }

    @Test
    @DisplayName("摘要引用既有分数/覆盖/差距，差距最多列 5 条")
    void summaryUsesExistingReportFields() {
        List<ClaimService.AdmittedFact> facts = List.of(fact(1, "c_java", "熟悉 Java"));
        MatchViews.Report report = report(
                List.of(requirement("req-1", List.of("Java"),
                        List.of(evidence("c_java", "熟悉 Java")))),
                List.of("缺 g1", "缺 g2", "缺 g3", "缺 g4", "缺 g5", "缺 g6"));

        JdTailoringService.Tailoring out = service.tailor(report, facts);

        assertThat(out.summaryBlock())
                .contains("匹配总分：85")
                .contains("已命中事实 1 条")
                .contains("缺 g1", "缺 g5")
                .doesNotContain("缺 g6")
                .contains("未经改写或新增事实");
    }

    @Test
    @DisplayName("无法计算的总分如实呈现，不伪造 0 或 100")
    void nullScoreStatedAsUncomputable() {
        MatchViews.ReportSummary summary = new MatchViews.ReportSummary(
                1, 0, 0, 0, 0, 1, 0, 0.0, 0, 0);
        MatchViews.Report report = new MatchViews.Report(
                "1", 1L, 1L, 1, 1L, "2026-01-01T00:00:00Z", "hash", "w1", "m1",
                null, "insufficient_evidence", 0.0, summary, List.of(),
                List.of(requirement("req-1", List.of(), List.of())), List.of(), List.of(),
                "claim_backed");

        JdTailoringService.Tailoring out = service.tailor(report, List.of());

        assertThat(out.summaryBlock()).contains("无法计算");
    }
}
