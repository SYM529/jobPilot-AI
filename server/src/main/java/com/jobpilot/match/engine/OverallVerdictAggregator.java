package com.jobpilot.match.engine;

import java.util.List;
import java.util.Objects;

import com.jobpilot.match.domain.MatchSummary;
import com.jobpilot.match.domain.MatchVerdict;
import com.jobpilot.match.domain.RequirementLevel;
import com.jobpilot.match.domain.RequirementMatch;

/**
 * 整体 verdict 聚合规则（E.4-B 正式裁决）。
 *
 * <p><b>裁决要求</b>：整体 verdict 必须"明确、确定性、可由匹配明细重算"，
 * 不允许随意挑一条单项结果当整体结论，也不允许冲突被高分或其他匹配项掩盖。
 *
 * <p>本类把聚合规则从引擎里**独立出来**，只依赖"逐条结果 + 摘要"，因此：
 * <ul>
 *   <li>可单独测试（不需要构造证据、不需要跑判定）；</li>
 *   <li>可被外部重算校验（给定明细必得同一结论）；</li>
 *   <li>规则变化时改动集中在一处。</li>
 * </ul>
 *
 * <h2>优先级表（自上而下，先命中者胜）</h2>
 * <table border="1">
 *   <caption>聚合优先级</caption>
 *   <tr><th>序</th><th>条件</th><th>整体 verdict</th><th>理由</th></tr>
 *   <tr><td>1</td><td>没有任何已评估要求（覆盖率 0）</td><td>{@code insufficient_evidence}</td>
 *       <td>没有证据就不能下任何结论</td></tr>
 *   <tr><td>2</td><td>存在<b>必需</b>项 {@code not_matched}</td><td>{@code not_matched}</td>
 *       <td>硬门槛被明确证伪，即使其他项全中也不构成"匹配"</td></tr>
 *   <tr><td>3</td><td>存在<b>必需</b>项 {@code conflicting_evidence}</td><td>{@code conflicting_evidence}</td>
 *       <td>硬门槛证据自相矛盾，无法判断，需人工确认</td></tr>
 *   <tr><td>4</td><td>覆盖率 &lt; 1，或存在<b>必需</b>项 {@code partially_matched}</td><td>{@code partially_matched}</td>
 *       <td>部分满足/部分未评估，不能宣称整体满足</td></tr>
 *   <tr><td>5</td><td>其余</td><td>{@code matched}</td><td>所有要求均有结论且满足</td></tr>
 * </table>
 *
 * <h2>两条边界说明</h2>
 * <ol>
 *   <li><b>只有必需项影响整体</b>：加分项不满足不会把整体拉成 {@code not_matched}；
 *       但它们仍出现在摘要计数与缺口列表里，不会被隐藏。</li>
 *   <li><b>冲突不会被"匹配"掩盖</b>：第 3 条优先于第 4/5 条；
 *       当整体是 {@code not_matched}（第 2 条）时，冲突项仍完整保留在明细、
 *       {@code summary.conflictingEvidenceCount} 与 {@code hard_gates} 中——
 *       整体 verdict 只是一个词，明细才是事实。</li>
 * </ol>
 */
public final class OverallVerdictAggregator {

    private OverallVerdictAggregator() {
    }

    /**
     * 聚合。
     *
     * @param results 逐条结果（不得为 null）
     * @param summary 摘要（用于覆盖率；应与 results 一致）
     * @return 整体判定
     */
    public static MatchVerdict aggregate(List<RequirementMatch> results, MatchSummary summary) {
        Objects.requireNonNull(results, "results 不能为 null");
        Objects.requireNonNull(summary, "summary 不能为 null");

        if (summary.evaluatedRequirements() == 0 || summary.evidenceCoverage() == 0) {
            return MatchVerdict.INSUFFICIENT_EVIDENCE;
        }
        if (anyRequired(results, MatchVerdict.NOT_MATCHED)) {
            return MatchVerdict.NOT_MATCHED;
        }
        if (anyRequired(results, MatchVerdict.CONFLICTING_EVIDENCE)) {
            return MatchVerdict.CONFLICTING_EVIDENCE;
        }
        if (summary.evidenceCoverage() < 1.0 || anyRequired(results, MatchVerdict.PARTIALLY_MATCHED)) {
            return MatchVerdict.PARTIALLY_MATCHED;
        }
        return MatchVerdict.MATCHED;
    }

    private static boolean anyRequired(List<RequirementMatch> results, MatchVerdict verdict) {
        return results.stream().anyMatch(result ->
                result.requirement().level() == RequirementLevel.REQUIRED
                        && result.verdict() == verdict);
    }
}
