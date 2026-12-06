package com.jobpilot.match.domain;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Instant;
import java.util.List;
import java.util.Objects;

/**
 * 匹配报告（E.4-A；E.4-B 补强）。
 *
 * <p>报告是**可解释结果**的完整载体：分数、覆盖率、逐条判定、证据、缺口与建议都在这里。
 * 只返回 {@code scoreTotal} 而不带明细的实现方式被明确禁止。
 *
 * <p><b>E.4-B 关键变更</b>：
 * <ol>
 *   <li>{@code scoreTotal} 变为<b>可空</b>：当没有任何可评估要求（全部证据不足/冲突）时，
 *       用 {@code null} 表示"无法计算"，而不是伪造 0 分或 100 分；</li>
 *   <li>新增 {@link #summary()}：把"分数"与"证据覆盖率/各类计数"并排呈现，
 *       避免"高分 = 证据充分"的误读。</li>
 * </ol>
 *
 * <p><b>绑定关系</b>：
 * <ul>
 *   <li>{@code resumeId + resumeVersionId + resumeVersionNo} —— 匹配依据的是**某一个具体版本**；</li>
 *   <li>{@code jobId + jobUpdatedAt + jdTextHash} —— {@code jobs} 表没有版本表，
 *       用"更新时间 + JD 摘要"作为职位内容的快照指纹。</li>
 * </ul>
 *
 * <p><b>证据来源</b>：本版本恒为 {@code resume_text}（Claim 表族尚未落地），
 * 报告不得声称做过事实核验。
 */
public record MatchReport(
        String reportVersion,
        long resumeId,
        long resumeVersionId,
        int resumeVersionNo,
        long jobId,
        Instant jobUpdatedAt,
        String jdTextHash,
        String weightConfigVersion,
        String modelVersion,
        BigDecimal scoreTotal,
        MatchVerdict overallVerdict,
        double coverage,
        MatchSummary summary,
        List<DimensionScore> dimensions,
        List<RequirementMatch> requirements,
        List<String> gaps,
        List<String> recommendations,
        String evidenceSource) {

    /** 分数上限。 */
    private static final BigDecimal MAX_SCORE = new BigDecimal("100");

    /** 分数小数位（与 {@code DECIMAL(6,3)} 一致）。 */
    private static final int SCALE = 3;

    public MatchReport {
        Objects.requireNonNull(reportVersion, "reportVersion 不能为 null");
        Objects.requireNonNull(overallVerdict, "overallVerdict 不能为 null");
        Objects.requireNonNull(weightConfigVersion, "weightConfigVersion 不能为 null");
        Objects.requireNonNull(modelVersion, "modelVersion 不能为 null");
        Objects.requireNonNull(evidenceSource, "evidenceSource 不能为 null");
        Objects.requireNonNull(jobUpdatedAt, "jobUpdatedAt 不能为 null");
        Objects.requireNonNull(summary, "summary 不能为 null");
        dimensions = dimensions == null ? List.of() : List.copyOf(dimensions);
        requirements = requirements == null ? List.of() : List.copyOf(requirements);
        gaps = gaps == null ? List.of() : List.copyOf(gaps);
        recommendations = recommendations == null ? List.of() : List.copyOf(recommendations);
        if (scoreTotal != null) {
            if (scoreTotal.compareTo(BigDecimal.ZERO) < 0
                    || scoreTotal.compareTo(MAX_SCORE) > 0) {
                throw new IllegalArgumentException("总分必须在 [0,100] 内");
            }
            if (scoreTotal.stripTrailingZeros().scale() > SCALE) {
                throw new IllegalArgumentException("总分小数位不得超过 3");
            }
        }
        if (coverage < 0 || coverage > 1) {
            throw new IllegalArgumentException("覆盖率必须在 [0,1] 内");
        }
        if (requirements.isEmpty()) {
            throw new IllegalArgumentException("匹配报告必须至少包含一条要求明细");
        }
        if (summary.totalRequirements() != requirements.size()) {
            throw new IllegalArgumentException("摘要的要求总数与明细不一致");
        }
        if (scoreTotal == null && summary.evaluatedRequirements() != 0) {
            throw new IllegalArgumentException("只有在没有任何可评估要求时才允许分数为 null");
        }
        if (scoreTotal != null && summary.evaluatedRequirements() == 0) {
            throw new IllegalArgumentException("没有可评估要求时不得给出分数（避免虚假 0 分）");
        }
        if (Math.abs(summary.evidenceCoverage() - coverage) > 1e-6) {
            throw new IllegalArgumentException("覆盖率与摘要不一致");
        }
    }

    /** 分数是否可计算（false 表示"证据不足，无法评分"）。 */
    public boolean scoreAvailable() {
        return scoreTotal != null;
    }

    /** 总分按三位小数呈现（与 {@code DECIMAL(6,3)} 的列定义一致）。 */
    public static BigDecimal roundScore(double raw) {
        // 先 valueOf 再 setScale：valueOf(double) 走 Double.toString，避免 0.1 的二进制尾数被带进结果。
        return BigDecimal.valueOf(raw).setScale(SCALE, RoundingMode.HALF_UP);
    }
}
