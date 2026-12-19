package com.jobpilot.application.service;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

import com.jobpilot.claim.service.ClaimService;
import com.jobpilot.match.api.MatchViews;

/**
 * JD 定向优化（安全三件套）：重排事实 + 命中标注 + 匹配摘要。
 *
 * <p><b>不可协商的约束</b>：本类<b>不改写任何事实原文</b>。
 * {@code claimText} 由调用方逐字传入，本类只做两件事：
 * <ol>
 *   <li><b>重排</b>：命中 JD 要求越多的事实越靠前；未命中的保持相对顺序置后；</li>
 *   <li><b>标注与摘要</b>：产出独立的标注行/摘要行，以 claimId 关联，
 *       不拼进事实正文——content 与 refs 仍同源、锚点校验不受影响。</li>
 * </ol>
 *
 * <p>命中信息<b>完全复用</b> {@link MatchViews.Report}（由 MatchReportCodec 从已落库的
 * 匹配报告解码），不重新解释 JD、不另算关键词。证据的 {@code claimId} 是关联键；
 * 报告中无 claimId 的证据（纯简历摘录模式）不参与标注——不猜测、不伪造命中。
 */
public final class JdTailoringService {

    /** 单条事实的 JD 命中标注。 */
    public record HitAnnotation(
            String claimId,
            List<String> matchedKeywords,
            List<String> requirementIds) {

        public HitAnnotation {
            matchedKeywords = matchedKeywords == null ? List.of() : List.copyOf(matchedKeywords);
            requirementIds = requirementIds == null ? List.of() : List.copyOf(requirementIds);
        }
    }

    /** 优化结果：重排后的事实顺序 + 逐条标注 + 摘要行。 */
    public record Tailoring(
            List<String> orderedClaimIds,
            Map<String, HitAnnotation> annotations,
            String summaryBlock) {

        public Tailoring {
            orderedClaimIds = List.copyOf(orderedClaimIds);
            annotations = Map.copyOf(annotations);
        }
    }

    /**
     * @param report 已落库的匹配报告视图（可为 null → 无命中信息，仅保持原序）
     * @param facts  服务端准入后的可用事实（本类按 claimId 建索引，不改文本）
     */
    public Tailoring tailor(MatchViews.Report report, List<ClaimService.AdmittedFact> facts) {
        List<String> claimIds = facts.stream()
                .map(f -> f.claim().claimId())
                .toList();

        // 建 claimId → 命中信息（从报告证据反查；同一 claim 命中多条要求则合并）
        Map<String, HitAnnotation> annotations = new LinkedHashMap<>();
        Map<String, Integer> hitCounts = new LinkedHashMap<>();
        if (report != null && report.requirements() != null) {
            for (MatchViews.Requirement req : report.requirements()) {
                for (MatchViews.Evidence ev : req.evidence()) {
                    String cid = ev.claimId();
                    if (cid == null || cid.isBlank()) {
                        continue; // 纯简历摘录证据无 claimId：不猜测命中
                    }
                    HitAnnotation merged = annotations.computeIfAbsent(cid,
                            k -> new HitAnnotation(k, List.of(), List.of()));
                    LinkedHashMap<String, String> kw = new LinkedHashMap<>();
                    for (String k : merged.matchedKeywords()) {
                        kw.put(k, k);
                    }
                    for (String k : req.matchedKeywords()) {
                        kw.put(k, k);
                    }
                    LinkedHashMap<String, String> rid = new LinkedHashMap<>();
                    for (String r : merged.requirementIds()) {
                        rid.put(r, r);
                    }
                    rid.put(req.requirementId(), req.requirementId());
                    annotations.put(cid, new HitAnnotation(
                            cid, new ArrayList<>(kw.keySet()), new ArrayList<>(rid.keySet())));
                    hitCounts.merge(cid, 1, Integer::sum);
                }
            }
        }

        // 重排：命中数降序；命中数相同按 claimIds 原序（稳定排序）
        Map<String, Integer> originalIndex = new LinkedHashMap<>();
        for (int i = 0; i < claimIds.size(); i++) {
            originalIndex.put(claimIds.get(i), i);
        }
        List<String> ordered = new ArrayList<>(claimIds);
        ordered.sort(Comparator
                .comparingInt((String cid) -> -hitCounts.getOrDefault(cid, 0))
                .thenComparingInt(cid -> originalIndex.getOrDefault(cid, Integer.MAX_VALUE)));

        return new Tailoring(ordered, annotations, buildSummary(report, hitCounts));
    }

    /** 摘要只引用报告既有字段，不臆造数字（无法计算的总分保持"无法计算"）。 */
    private static String buildSummary(MatchViews.Report report, Map<String, Integer> hitCounts) {
        if (report == null) {
            return "本次未附带匹配报告，简历按事实原有顺序呈现（无 JD 命中标注）。";
        }
        StringBuilder out = new StringBuilder();
        out.append("【本职位匹配摘要】\n");
        if (report.scoreTotal() != null) {
            out.append("匹配总分：").append(report.scoreTotal().stripTrailingZeros().toPlainString())
                    .append("；");
        } else {
            out.append("匹配总分：无法计算（无足够可评估证据）；");
        }
        out.append("已命中事实 ").append(hitCounts.size()).append(" 条；\n");
        MatchViews.ReportSummary s = report.summary();
        if (s != null) {
            out.append("要求 ").append(s.totalRequirements()).append(" 条，")
                    .append("证据覆盖 ").append(String.format("%.0f%%", s.evidenceCoverage() * 100))
                    .append("；\n");
        }
        List<String> gaps = report.gaps();
        if (gaps != null && !gaps.isEmpty()) {
            out.append("差距：");
            for (int i = 0; i < Math.min(gaps.size(), 5); i++) {
                if (i > 0) {
                    out.append("；");
                }
                out.append(gaps.get(i));
            }
            out.append("。\n");
        }
        out.append("说明：以上基于已确认事实与既有匹配报告，未经改写或新增事实。\n");
        return out.toString();
    }
}
