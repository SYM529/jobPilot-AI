package com.jobpilot.resume.extract;

import java.util.List;
import java.util.Objects;

import com.jobpilot.claim.domain.ClaimType;

/**
 * 独立的候选校验层（E.5-C）：对抽取结果做<b>二次校验</b>，全部通过才允许入库。
 *
 * <p><b>为什么独立</b>：AI 返回的偏移、证据、定位都不可信——即使规则抽取器
 * "按构造正确"，校验层也照单全查；未来换成真实模型后，这里就是拦截
 * "模型编造原文/偏移/页码"的唯一防线。校验不依赖传输层实现，
 * 传输层不冒充校验层。
 *
 * <h2>逐条规则</h2>
 * <ol>
 *   <li>类别必须是 {@link ClaimType} 合法值（未知类别拒绝）；</li>
 *   <li>事实文本与证据文本非空白；</li>
 *   <li>偏移在原文范围内（越界拒绝）；</li>
 *   <li>{@code endOffset - startOffset == evidenceText.length()}（长度不一致拒绝）；</li>
 *   <li>原文 {@code [start,end)} 区间与证据<b>逐字一致</b>（不一致拒绝——
 *       这一条拦截"模型复述/改写原文"）；</li>
 *   <li>段落序号与偏移所在行一致（不一致拒绝）——段落序号为 <b>1-based</b>
 *       （E.9-R1）：起始偏移之前的换行符个数 + 1；{@code paragraph = null} 表示
 *       "无法确定段落"，此时跳过一致性判定但仍接受（E.9-R2）；</li>
 *   <li>{@code page} 若存在必须 ≥ 1（纯文本抽取恒为 null，出现页码说明编造）；</li>
 *   <li>置信度若存在必须在 [0,1]（超出拒绝）；</li>
 *   <li>同批次内（类别, 事实文本）完全相同的重复候选只保留首条。</li>
 * </ol>
 *
 * <p><b>被拒绝的候选不会进入正常匹配流程</b>：它们不创建 Claim、不创建
 * Evidence，只作为"无可靠原文证据"的待人工处理结果返回给前端明示。
 */
public final class FactCandidateValidator {

    private FactCandidateValidator() {
    }

    /** 校验通过的候选（附带解析后的类别）。 */
    public record Validated(ResumeFactExtractor.FactCandidate candidate, ClaimType claimType) {
    }

    /** 被拒绝的候选（保留原样 + 机器可读原因；绝不静默丢弃）。 */
    public record Rejected(ResumeFactExtractor.FactCandidate candidate, String reason) {
    }

    /**
     * 校验报告。
     *
     * @param totalCount        输入候选总数
     * @param valid             通过全部规则的候选
     * @param rejected          被拒绝的候选（含原因）
     * @param duplicatesInBatch 同批次重复候选数（非错误，计数明示）
     */
    public record Report(
            int totalCount,
            List<Validated> valid,
            List<Rejected> rejected,
            int duplicatesInBatch) {

        public static Report empty() {
            return new Report(0, List.of(), List.of(), 0);
        }
    }

    /**
     * 校验候选列表。
     *
     * @param candidates 抽取器返回的候选（可能含非法数据）
     * @param resumeText 简历原文（校验基准）
     */
    public static Report validate(
            List<ResumeFactExtractor.FactCandidate> candidates, String resumeText) {
        Objects.requireNonNull(resumeText, "resumeText 不能为 null");
        if (candidates == null || candidates.isEmpty()) {
            return Report.empty();
        }
        List<Validated> valid = new java.util.ArrayList<>();
        List<Rejected> rejected = new java.util.ArrayList<>();
        java.util.Set<String> seen = new java.util.LinkedHashSet<>();
        int duplicates = 0;

        for (ResumeFactExtractor.FactCandidate candidate : candidates) {
            if (candidate == null) {
                rejected.add(new Rejected(null, "null_candidate"));
                continue;
            }
            String dupKey = candidate.category() + "\n" + candidate.factText();
            if (!seen.add(dupKey)) {
                duplicates++;
                continue;
            }

            String reason = check(candidate, resumeText);
            if (reason != null) {
                rejected.add(new Rejected(candidate, reason));
                continue;
            }
            valid.add(new Validated(candidate, ClaimType.fromDbValue(candidate.category())));
        }
        return new Report(candidates.size(), List.copyOf(valid), List.copyOf(rejected), duplicates);
    }

    /**
     * 计算某偏移所在的段落序号（<b>1-based</b>，E.9-R1）。
     *
     * <p>第一段为 1；起始偏移之前每遇到一个换行符，段落序号加 1。
     * 例：偏移 0 → 1；第一行结束后（"\n" 之后）的偏移 → 2。
     */
    private static int paragraphOf(String text, int endExclusive) {
        int newlines = 0;
        for (int index = 0; index < endExclusive; index++) {
            if (text.charAt(index) == '\n') {
                newlines++;
            }
        }
        return newlines + 1;
    }

    /** 逐条规则检查；返回失败原因，{@code null} 表示通过。 */
    private static String check(ResumeFactExtractor.FactCandidate candidate, String resumeText) {
        ClaimType claimType;
        try {
            claimType = ClaimType.fromDbValue(candidate.category());
        } catch (IllegalArgumentException ex) {
            return "unknown_category";
        }
        if (candidate.factText() == null || candidate.factText().isBlank()) {
            return "empty_fact_text";
        }
        if (candidate.evidenceText() == null || candidate.evidenceText().isBlank()) {
            return "empty_evidence_text";
        }
        int start = candidate.startOffset();
        int end = candidate.endOffset();
        if (start < 0 || end > resumeText.length() || end <= start) {
            return "offset_out_of_range";
        }
        if (end - start != candidate.evidenceText().length()) {
            return "offset_length_mismatch";
        }
        if (!resumeText.substring(start, end).equals(candidate.evidenceText())) {
            // 逐字校验：拦截"模型改写/复述原文"
            return "evidence_not_verbatim";
        }
        // E.9-R1：1-based；E.9-R2：null = 无法确定段落，跳过一致性判定（不放行任何伪造值）
        if (candidate.paragraph() != null && candidate.paragraph() != paragraphOf(resumeText, start)) {
            return "paragraph_mismatch";
        }
        if (candidate.page() != null && candidate.page() < 1) {
            return "invalid_page";
        }
        if (candidate.confidence() != null
                && (candidate.confidence().signum() < 0
                        || candidate.confidence().compareTo(java.math.BigDecimal.ONE) > 0)) {
            return "invalid_confidence";
        }
        return null;
    }
}
