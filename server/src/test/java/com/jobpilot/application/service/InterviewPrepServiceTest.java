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
 * 面试准备测试：基于已确认事实 + 匹配报告的确定性问答（不编造）。
 */
class InterviewPrepServiceTest {

    private static ClaimService.AdmittedFact fact(String claimId, String text) {
        Claim claim = new Claim(
                1L, 7L, "cf_" + claimId, claimId, 1, ClaimType.SKILL, text,
                "a".repeat(64), ClaimSourceType.RESUME_PARSED,
                ClaimVerificationStatus.VERIFIED, null, null,
                Instant.parse("2026-01-01T00:00:00Z"), Instant.parse("2026-01-01T00:00:00Z"), null);
        return new ClaimService.AdmittedFact(claim, List.of());
    }

    private static MatchViews.Evidence evidence(String claimId, String text) {
        return new MatchViews.Evidence("claim_evidence", text, null, null, claimId,
                "cf_" + claimId, "ev_" + claimId, "verified", 1, "resume_parsed");
    }

    private static MatchViews.Requirement req(
            String id, String rawText, String verdict, List<String> keywords,
            List<MatchViews.Evidence> evidence) {
        return new MatchViews.Requirement(id, "skill", "required", rawText, rawText,
                verdict, "说明", "REASON", keywords, List.of(), evidence);
    }

    private static MatchViews.Report report(BigDecimal score, List<MatchViews.Requirement> reqs) {
        MatchViews.ReportSummary summary = new MatchViews.ReportSummary(
                reqs.size(), reqs.size(), 1, 0, 0, reqs.size() - 1, 0, 1.0, 0, 0);
        return new MatchViews.Report("1", 1L, 1L, 1, 1L, "2026-01-01T00:00:00Z", "hash",
                "w1", "m1", score, "partially_matched", 1.0, summary, List.of(), reqs,
                List.of(), List.of(), "claim_backed");
    }

    @Test
    @DisplayName("命中要求 → 事实支撑题：带事实原文（取自事实库）+ STAR 提示；未命中 → 差距题在后再现")
    void buildsFactBasedAndGapQuestions() {
        List<MatchViews.Requirement> reqs = List.of(
                req("req-1", "精通 Spring Boot", "insufficient_evidence", List.of(),
                        List.of()),
                req("req-2", "熟悉 Java", "matched", List.of("java"),
                        List.of(evidence("c_java", "java"))));
        List<ClaimService.AdmittedFact> facts = List.of(
                fact("c_java", "熟悉 Java 17 并发编程"));

        InterviewPrepService.InterviewPrep prep = InterviewPrepService.build(
                3L, 14L, "高级 Java 后端工程师", "云启科技", 7L,
                report(new BigDecimal("66.667"), reqs), facts);

        assertThat(prep.questionCount()).isEqualTo(2);
        assertThat(prep.factBasedCount()).isEqualTo(1);
        assertThat(prep.gapCount()).isEqualTo(1);
        assertThat(prep.scoreText()).isEqualTo("66.667");
        // 事实支撑题在前，差距题在后
        assertThat(prep.questions().get(0).kind()).isEqualTo("fact_based");
        assertThat(prep.questions().get(1).kind()).isEqualTo("gap");

        var hit = prep.questions().get(0);
        assertThat(hit.question()).contains("请结合你的真实经历说明").contains("熟悉 Java");
        assertThat(hit.facts()).hasSize(1);
        assertThat(hit.facts().get(0).claimId()).isEqualTo("c_java");
        // 事实文本取自事实库原文（不是证据里的短片段）
        assertThat(hit.facts().get(0).text()).isEqualTo("熟悉 Java 17 并发编程");
        assertThat(hit.starHint()).contains("STAR").contains("不要补造细节");

        var gap = prep.questions().get(1);
        assertThat(gap.question()).contains("如果面试官问到").contains("精通 Spring Boot");
        assertThat(gap.starHint()).contains("没有已确认事实支撑").contains("不要编造");
    }

    @Test
    @DisplayName("部分命中同样算事实支撑题；无证据的 matched 不当事实题；分数 null 如实呈现")
    void partiallyMatchedAndNullScore() {
        List<MatchViews.Requirement> reqs = List.of(
                req("req-1", "熟悉 Redis", "partially_matched", List.of("redis"),
                        List.of(evidence("c_redis", "redis"))),
                req("req-2", "了解 Kafka", "matched", List.of(), List.of()));
        InterviewPrepService.InterviewPrep prep = InterviewPrepService.build(
                3L, 14L, "职位", "公司", 7L,
                report(null, reqs), List.of(fact("c_redis", "使用 Redis 做缓存")));

        assertThat(prep.scoreText()).isEqualTo("无法计算");
        assertThat(prep.factBasedCount()).isEqualTo(1);
        assertThat(prep.gapCount()).isEqualTo(1);
        assertThat(prep.questions().get(0).kind()).isEqualTo("fact_based");
        assertThat(prep.questions().get(0).question()).contains("熟悉 Redis");
        assertThat(prep.questions().get(1).kind()).isEqualTo("gap");
    }

    @Test
    @DisplayName("纯简历摘录证据（无 claimId）→ 仍作为事实题，claimId 为空，文本回退证据片段")
    void resumeExcerptWithoutClaimId() {
        MatchViews.Evidence excerpt = new MatchViews.Evidence(
                "resume_excerpt", "熟悉 Python 与 FastAPI", 0, 10, null, null, null, null, null, null);
        InterviewPrepService.InterviewPrep prep = InterviewPrepService.build(
                3L, 14L, "职位", "公司", 7L,
                report(new BigDecimal("80"), List.of(
                        req("req-1", "熟悉 Python", "matched", List.of("python"), List.of(excerpt)))),
                List.of());

        assertThat(prep.factBasedCount()).isEqualTo(1);
        assertThat(prep.questions().get(0).kind()).isEqualTo("fact_based");
        assertThat(prep.questions().get(0).facts().get(0).claimId()).isNull();
        assertThat(prep.questions().get(0).facts().get(0).text()).isEqualTo("熟悉 Python 与 FastAPI");
    }

    @Test
    @DisplayName("无任何要求时：0 题、notice 说明由规则生成")
    void emptyRequirements() {
        InterviewPrepService.InterviewPrep prep = InterviewPrepService.build(
                3L, 14L, "职位", "公司", 7L, report(null, List.of()), List.of());
        assertThat(prep.questionCount()).isZero();
        assertThat(prep.notice()).contains("基于已确认事实");
    }
}
