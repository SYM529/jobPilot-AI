package com.jobpilot.match.domain;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.math.BigDecimal;
import java.time.Instant;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * {@code score_total} 的领域约束（E.4-C1：Double → BigDecimal）。
 *
 * <p>锁三件事：
 * <ol>
 *   <li>范围 [0,100]，NULL 合法（= 无法计算，Q-15）；</li>
 *   <li>小数位不超过 3（与 {@code DECIMAL(6,3)} 一致）；</li>
 *   <li>按<b>数值</b>比较而不是按 scale 比较（{@code 100} 与 {@code 100.000} 等价）。</li>
 * </ol>
 */
class JobMatchScoreTest {

    @Test
    @DisplayName("边界值 0 与 100 合法（含三位小数形式）")
    void boundariesAreAllowed() {
        assertThat(row(new BigDecimal("0.000")).scoreTotal()).isEqualByComparingTo("0");
        assertThat(row(new BigDecimal("100.000")).scoreTotal()).isEqualByComparingTo("100");
        assertThat(row(BigDecimal.ZERO).scoreTotal()).isEqualByComparingTo("0");
        assertThat(row(new BigDecimal("100")).scoreTotal()).isEqualByComparingTo("100");
    }

    @Test
    @DisplayName("NULL 合法：表示没有可评估要求，不是 0 分")
    void nullIsAllowed() {
        assertThat(row(null).scoreTotal()).isNull();
    }

    @Test
    @DisplayName("三位小数合法，第四位小数被拒绝（DECIMAL(6,3) 存不下）")
    void scaleIsLimitedToThree() {
        assertThat(row(new BigDecimal("61.500")).scoreTotal()).isEqualByComparingTo("61.5");
        assertThatThrownBy(() -> row(new BigDecimal("61.5001")))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("小数位");
    }

    @Test
    @DisplayName("越界拒绝：负数与大于 100")
    void outOfRangeIsRejected() {
        assertThatThrownBy(() -> row(new BigDecimal("-0.001")))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("0,100");
        assertThatThrownBy(() -> row(new BigDecimal("100.001")))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("0,100");
    }

    @Test
    @DisplayName("报告层同规则：null 与已评估数必须互相一致（双向不变量）")
    void reportScoreInvariant() {
        // 1 条要求、0 条可评估（全部证据不足）→ 不允许给分
        MatchSummary noEvaluation = new MatchSummary(1, 0, 0, 0, 0, 1, 0, 0.0, 1, 0);
        assertThatThrownBy(() -> report(new BigDecimal("0"), noEvaluation))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("没有可评估要求");

        // 有可评估要求 → 不允许为 null（否则等于"无法计算"被滥用）
        MatchSummary evaluated = new MatchSummary(1, 1, 1, 0, 0, 0, 0, 1.0, 1, 1);
        assertThatThrownBy(() -> report(null, evaluated))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("才允许分数为 null");
    }

    @Test
    @DisplayName("roundScore：保留三位小数，按 HALF_UP 舍入，且不引入二进制尾数")
    void roundScoreKeepsThreeDecimals() {
        assertThat(MatchReport.roundScore(61.5)).isEqualByComparingTo("61.500");
        assertThat(MatchReport.roundScore(61.5).scale()).isEqualTo(3);
        assertThat(MatchReport.roundScore(0.1)).isEqualByComparingTo("0.100");
        assertThat(MatchReport.roundScore(33.3335)).isEqualByComparingTo("33.334");
    }

    // ------------------------------------------------------------------

    private static JobMatch row(BigDecimal score) {
        return new JobMatch(1, 7, 5, 1, 11, score, MatchVerdict.MATCHED,
                "[]", "{}", "[]", "[]", "rules-mvp-2", "mvp-1",
                Instant.parse("2026-11-27T12:00:00Z"));
    }

    private static MatchReport report(BigDecimal score, MatchSummary summary) {
        JobRequirement requirement = new JobRequirement(
                "req-1", RequirementCategory.SKILL, RequirementLevel.REQUIRED,
                "熟悉 Java", "熟悉 Java", java.util.List.of("java"), null, null, 0, 7, false);
        RequirementMatch match = new RequirementMatch(
                requirement, MatchDimension.SKILLS, MatchVerdict.MATCHED,
                "解释", "keyword_found", java.util.List.of("java"), java.util.List.of(),
                java.util.List.of(EvidenceExcerpt.ofResumeExcerpt("熟悉 Java", 0)));
        return new MatchReport(
                "e4c1-1", 1, 11, 3, 5, Instant.parse("2026-11-27T00:00:00Z"), "a".repeat(64),
                "mvp-1", "rules-mvp-2", score, MatchVerdict.MATCHED,
                summary.evidenceCoverage(), summary,
                java.util.List.of(), java.util.List.of(match),
                java.util.List.of(), java.util.List.of(), "resume_text");
    }
}
