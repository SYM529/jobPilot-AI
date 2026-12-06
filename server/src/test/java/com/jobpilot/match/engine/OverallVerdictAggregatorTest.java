package com.jobpilot.match.engine;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import com.jobpilot.match.domain.EvidenceExcerpt;
import com.jobpilot.match.domain.JobRequirement;
import com.jobpilot.match.domain.MatchDimension;
import com.jobpilot.match.domain.MatchSummary;
import com.jobpilot.match.domain.MatchVerdict;
import com.jobpilot.match.domain.RequirementCategory;
import com.jobpilot.match.domain.RequirementLevel;
import com.jobpilot.match.domain.RequirementMatch;

/**
 * 整体 verdict 聚合规则测试（E.4-B 正式裁决）。
 *
 * <p>裁决要求：整体 verdict 必须确定、可由明细重算，且**冲突不能被匹配项掩盖**。
 * 这里直接构造逐条结果，不经过证据检索——聚合规则的测试不该依赖另一层逻辑。
 */
class OverallVerdictAggregatorTest {

    private static final String SNIPPET = "熟悉 Java";

    @Test
    @DisplayName("全部证据不足 → insufficient_evidence")
    void allInsufficient() {
        List<RequirementMatch> items = List.of(
                item(RequirementLevel.REQUIRED, MatchVerdict.INSUFFICIENT_EVIDENCE),
                item(RequirementLevel.PREFERRED, MatchVerdict.INSUFFICIENT_EVIDENCE));

        assertThat(OverallVerdictAggregator.aggregate(items, MatchSummary.from(items)))
                .isEqualTo(MatchVerdict.INSUFFICIENT_EVIDENCE);
    }

    @Test
    @DisplayName("高分不能掩盖必需项的不满足：9 条匹配 + 1 条必需不满足 → not_matched")
    void manyMatchedCannotMaskRequiredFailure() {
        List<RequirementMatch> items = new java.util.ArrayList<>();
        for (int index = 0; index < 9; index++) {
            items.add(item(RequirementLevel.REQUIRED, MatchVerdict.MATCHED));
        }
        items.add(item(RequirementLevel.REQUIRED, MatchVerdict.NOT_MATCHED));

        assertThat(OverallVerdictAggregator.aggregate(items, MatchSummary.from(items)))
                .isEqualTo(MatchVerdict.NOT_MATCHED);
    }

    @Test
    @DisplayName("高分不能掩盖必需项的证据冲突：9 条匹配 + 1 条必需冲突 → conflicting_evidence")
    void manyMatchedCannotMaskRequiredConflict() {
        List<RequirementMatch> items = new java.util.ArrayList<>();
        for (int index = 0; index < 9; index++) {
            items.add(item(RequirementLevel.REQUIRED, MatchVerdict.MATCHED));
        }
        items.add(item(RequirementLevel.REQUIRED, MatchVerdict.CONFLICTING_EVIDENCE));

        assertThat(OverallVerdictAggregator.aggregate(items, MatchSummary.from(items)))
                .isEqualTo(MatchVerdict.CONFLICTING_EVIDENCE);
    }

    @Test
    @DisplayName("不满足优先于冲突（优先级表第 2 条先于第 3 条），但冲突仍完整保留在明细与计数中")
    void notMatchedOutranksConflictButConflictRemainsVisible() {
        List<RequirementMatch> items = List.of(
                item(RequirementLevel.REQUIRED, MatchVerdict.NOT_MATCHED),
                item(RequirementLevel.REQUIRED, MatchVerdict.CONFLICTING_EVIDENCE));

        MatchSummary summary = MatchSummary.from(items);
        assertThat(OverallVerdictAggregator.aggregate(items, summary))
                .isEqualTo(MatchVerdict.NOT_MATCHED);
        // 关键：冲突没有被吞掉
        assertThat(summary.conflictingEvidenceCount()).isEqualTo(1);
        assertThat(summary.notMatchedCount()).isEqualTo(1);
        assertThat(items).anyMatch(item -> item.verdict() == MatchVerdict.CONFLICTING_EVIDENCE);
    }

    @Test
    @DisplayName("只有加分项不满足：整体仍为 matched（但计数里必须能看到 1 条不满足）")
    void preferredFailureDoesNotDriveOverallToNotMatched() {
        List<RequirementMatch> items = List.of(
                item(RequirementLevel.REQUIRED, MatchVerdict.MATCHED),
                item(RequirementLevel.PREFERRED, MatchVerdict.NOT_MATCHED));

        MatchSummary summary = MatchSummary.from(items);
        // 规则：只有"必需"级别的失败影响整体结论（见聚合器优先级表第 2/3/4 条）
        assertThat(OverallVerdictAggregator.aggregate(items, summary))
                .isEqualTo(MatchVerdict.MATCHED);
        // 但事实不会被隐藏：不满足计数与缺口仍然存在
        assertThat(summary.notMatchedCount()).isEqualTo(1);
        assertThat(summary.evaluatedRequirements()).isEqualTo(2);
    }

    @Test
    @DisplayName("必需项部分满足 → partially_matched")
    void requiredPartial() {
        List<RequirementMatch> items = List.of(
                item(RequirementLevel.REQUIRED, MatchVerdict.MATCHED),
                item(RequirementLevel.REQUIRED, MatchVerdict.PARTIALLY_MATCHED));

        assertThat(OverallVerdictAggregator.aggregate(items, MatchSummary.from(items)))
                .isEqualTo(MatchVerdict.PARTIALLY_MATCHED);
    }

    @Test
    @DisplayName("全部满足且有结论 → matched")
    void allMatched() {
        List<RequirementMatch> items = List.of(
                item(RequirementLevel.REQUIRED, MatchVerdict.MATCHED),
                item(RequirementLevel.PREFERRED, MatchVerdict.MATCHED));

        assertThat(OverallVerdictAggregator.aggregate(items, MatchSummary.from(items)))
                .isEqualTo(MatchVerdict.MATCHED);
    }

    @Test
    @DisplayName("确定性：同一组明细重复聚合结果一致，且不是'随便取一条'")
    void deterministicAndNotAnArbitraryPick() {
        List<RequirementMatch> items = List.of(
                item(RequirementLevel.REQUIRED, MatchVerdict.MATCHED),
                item(RequirementLevel.REQUIRED, MatchVerdict.CONFLICTING_EVIDENCE),
                item(RequirementLevel.PREFERRED, MatchVerdict.NOT_MATCHED));

        MatchSummary summary = MatchSummary.from(items);
        MatchVerdict first = OverallVerdictAggregator.aggregate(items, summary);
        MatchVerdict second = OverallVerdictAggregator.aggregate(items, summary);

        assertThat(first).isEqualTo(second).isEqualTo(MatchVerdict.CONFLICTING_EVIDENCE);
        // 明细里存在 not_matched（加分项）、matched（必需项），但整体不是它们中的任意一条
        assertThat(items).anyMatch(item -> item.verdict() == MatchVerdict.NOT_MATCHED);
        assertThat(items).anyMatch(item -> item.verdict() == MatchVerdict.MATCHED);
    }

    @Test
    @DisplayName("E.4-C1：只有加分项冲突 → 整体不是 conflicting（非必需项不决定结论），但冲突计数保留")
    void preferredConflictDoesNotDecideOverallButStaysCounted() {
        List<RequirementMatch> items = List.of(
                item(RequirementLevel.REQUIRED, MatchVerdict.MATCHED),
                item(RequirementLevel.PREFERRED, MatchVerdict.CONFLICTING_EVIDENCE));

        MatchSummary summary = MatchSummary.from(items);
        // 冲突项属"未评估"，覆盖率 0.5 < 1 → 按优先级表第 4 条降为 partially，
        // 而不是第 3 条的 conflicting（第 3 条只认必需项）
        assertThat(OverallVerdictAggregator.aggregate(items, summary))
                .isEqualTo(MatchVerdict.PARTIALLY_MATCHED);
        assertThat(summary.conflictingEvidenceCount()).isEqualTo(1);
        assertThat(summary.evaluatedRequirements()).isEqualTo(1);
    }

    @Test
    @DisplayName("E.4-C1：非必需项的各类问题都保留在计数里（不得因为不影响整体而被隐藏）")
    void nonRequiredProblemsRemainVisible() {
        List<RequirementMatch> items = List.of(
                item(RequirementLevel.REQUIRED, MatchVerdict.MATCHED),
                item(RequirementLevel.PREFERRED, MatchVerdict.NOT_MATCHED),
                item(RequirementLevel.PREFERRED, MatchVerdict.PARTIALLY_MATCHED),
                item(RequirementLevel.PREFERRED, MatchVerdict.INSUFFICIENT_EVIDENCE));

        MatchSummary summary = MatchSummary.from(items);
        assertThat(summary.notMatchedCount()).isEqualTo(1);
        assertThat(summary.partiallyMatchedCount()).isEqualTo(1);
        assertThat(summary.insufficientEvidenceCount()).isEqualTo(1);
        assertThat(summary.totalRequirements()).isEqualTo(4);
        // 未评估 1 条 → 覆盖率 0.75，整体不可能是 matched
        assertThat(summary.evidenceCoverage()).isEqualTo(0.75);
        assertThat(OverallVerdictAggregator.aggregate(items, summary))
                .isEqualTo(MatchVerdict.PARTIALLY_MATCHED);
    }

    // ------------------------------------------------------------------
    // 夹具
    // ------------------------------------------------------------------

    private static int sequence = 0;

    private static RequirementMatch item(RequirementLevel level, MatchVerdict verdict) {
        sequence++;
        JobRequirement requirement = new JobRequirement(
                "req-" + sequence, RequirementCategory.SKILL, level,
                SNIPPET, SNIPPET, List.of("java"), null, null,
                0, SNIPPET.length(), false);
        boolean needsEvidence = verdict == MatchVerdict.MATCHED
                || verdict == MatchVerdict.PARTIALLY_MATCHED
                || verdict == MatchVerdict.CONFLICTING_EVIDENCE;
        List<EvidenceExcerpt> evidence = needsEvidence
                ? List.of(EvidenceExcerpt.ofResumeExcerpt(SNIPPET, 0))
                : List.of();
        return new RequirementMatch(
                requirement, MatchDimension.SKILLS, verdict,
                "夹具解释", "fixture", List.of("java"), List.of(), evidence);
    }
}
