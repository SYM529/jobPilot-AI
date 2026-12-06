package com.jobpilot.match.service;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;

import tools.jackson.databind.json.JsonMapper;

import com.jobpilot.match.api.MatchViews;
import com.jobpilot.match.domain.JobMatch;
import com.jobpilot.match.domain.MatchReport;
import com.jobpilot.match.domain.MatchVerdict;
import com.jobpilot.match.domain.RequirementLevel;

/**
 * 报告与 {@code job_matches} JSON 列之间的编解码（E.4-A）。
 *
 * <p><b>列映射</b>（ddl-spec §3.11）：
 * <ul>
 *   <li>{@code dim_scores} ← 维度数组；</li>
 *   <li>{@code reasons} ← 解释包（报告版本、覆盖率、逐条结果、建议、证据来源）；</li>
 *   <li>{@code gaps} ← 缺口数组；</li>
 *   <li>{@code hard_gates} ← 未满足的必需条件。</li>
 * </ul>
 * 其余字段（总分、结论、模型版本、权重版本、id、时间）落在各自的标量列。
 *
 * <p>编解码使用**同一个** {@link JsonMapper} 实例与同一组 record，
 * 因此写入的形状与读出的形状天然一致；不做"手工拼 JSON"。
 */
public class MatchReportCodec {

    /** 落库后的四段 JSON。 */
    public record Parts(String dimScores, String reasons, String gaps, String hardGates) {
    }

    /** {@code reasons} 列的内容结构（E.4-B 增加 {@code scoreTotal} 与 {@code summary}）。 */
    record ReasonsEnvelope(
            String reportVersion,
            long resumeId,
            int resumeVersionNo,
            String jobUpdatedAt,
            String jdTextHash,
            /** 分数；null = 无可评估要求（无法计算）。以 envelope 为准，不依赖 DB 列。 */
            BigDecimal scoreTotal,
            double coverage,
            MatchViews.ReportSummary summary,
            List<MatchViews.Requirement> requirements,
            List<String> recommendations,
            String evidenceSource) {
    }

    private final JsonMapper json;

    public MatchReportCodec(JsonMapper json) {
        this.json = json;
    }

    /** 编码：报告 → 四个列的 JSON 文本。 */
    public Parts encode(MatchReport report) {
        MatchViews.Report view = MatchViews.Report.from(report);
        List<MatchViews.Gate> gates = hardGates(report);
        ReasonsEnvelope envelope = new ReasonsEnvelope(
                report.reportVersion(),
                report.resumeId(),
                report.resumeVersionNo(),
                report.jobUpdatedAt().toString(),
                report.jdTextHash(),
                report.scoreTotal(),
                report.coverage(),
                MatchViews.ReportSummary.from(report.summary()),
                view.requirements(),
                report.recommendations(),
                report.evidenceSource());
        return new Parts(
                json.writeValueAsString(view.dimensions()),
                json.writeValueAsString(envelope),
                json.writeValueAsString(report.gaps()),
                json.writeValueAsString(gates));
    }

    /**
     * 解码：行 → 报告视图。
     *
     * <p><b>分数以 {@code reasons} 里的 envelope 为准</b>，不读 {@code score_total} 列：
     * 该列在 E.4-B 裁决（Q-15）后可空，但**历史行可能带着旧的 0.000 占位值**，
     * 直接读列会把"无法计算"显示成"0 分"。envelope 是生成报告那一刻的原始结论，永远一致。
     *
     * <p>缺失/损坏的 JSON 视为数据错误，抛异常而不是返回空报告。
     */
    public MatchViews.Report decode(JobMatch row) {
        MatchViews.Dimension[] dimensions = json.readValue(row.dimScoresJson(), MatchViews.Dimension[].class);
        ReasonsEnvelope envelope = json.readValue(row.reasonsJson(), ReasonsEnvelope.class);
        String[] gaps = json.readValue(row.gapsJson(), String[].class);
        if (envelope == null || envelope.requirements() == null || envelope.summary() == null) {
            throw new IllegalStateException("job_matches.reasons 结构不完整：id=" + row.id());
        }
        if (envelope.summary().totalRequirements() != envelope.requirements().size()) {
            throw new IllegalStateException("job_matches.reasons 摘要与明细数量不一致：id=" + row.id());
        }
        return new MatchViews.Report(
                envelope.reportVersion(),
                envelope.resumeId(),
                row.resumeVersionId(),
                envelope.resumeVersionNo(),
                row.jobId(),
                envelope.jobUpdatedAt(),
                envelope.jdTextHash(),
                row.weightConfigVersion(),
                row.modelVersion(),
                envelope.scoreTotal(),
                row.verdict().dbValue(),
                envelope.coverage(),
                envelope.summary(),
                List.of(dimensions),
                envelope.requirements(),
                List.of(gaps),
                envelope.recommendations() == null ? List.of() : envelope.recommendations(),
                envelope.evidenceSource());
    }

    /**
     * 只取分数（列表用）。
     *
     * <p>列表不能直接读 {@code score_total} 列：该列无法计算时写的是 0.000 占位，
     * 直接读会把"无法计算"显示成"0 分"。这里从 {@code reasons} 的 envelope 取真实值。
     * 解析失败返回 {@code null}（列表场景不因单行损坏而整体 500；详情接口仍会明确报错）。
     */
    public BigDecimal scoreOf(JobMatch row) {
        try {
            ReasonsEnvelope envelope = json.readValue(row.reasonsJson(), ReasonsEnvelope.class);
            return envelope == null ? null : envelope.scoreTotal();
        } catch (RuntimeException ex) {
            return null;
        }
    }

    /** 硬门槛：必需级别且判定为"不满足"或"证据冲突"的条目。 */
    private static List<MatchViews.Gate> hardGates(MatchReport report) {
        List<MatchViews.Gate> gates = new ArrayList<>();
        report.requirements().stream()
                .filter(item -> item.requirement().level() == RequirementLevel.REQUIRED)
                .filter(item -> item.verdict() == MatchVerdict.NOT_MATCHED
                        || item.verdict() == MatchVerdict.CONFLICTING_EVIDENCE)
                .forEach(item -> gates.add(new MatchViews.Gate(
                        item.requirement().requirementId(),
                        item.requirement().category().apiValue(),
                        item.requirement().rawText(),
                        item.verdict().dbValue(),
                        item.explanation())));
        return gates;
    }

    /** 供测试：把 ISO 时间串解析回 Instant（损坏时抛异常）。 */
    static Instant parseInstant(String value) {
        return Instant.parse(value);
    }
}
