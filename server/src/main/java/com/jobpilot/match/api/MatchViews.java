package com.jobpilot.match.api;

import java.math.BigDecimal;
import java.util.List;

import com.jobpilot.match.domain.DimensionScore;
import com.jobpilot.match.domain.EvidenceExcerpt;
import com.jobpilot.match.domain.JobMatch;
import com.jobpilot.match.domain.MatchReport;
import com.jobpilot.match.domain.MatchSummary;
import com.jobpilot.match.domain.RequirementMatch;

/**
 * 匹配相关的对外视图（E.4-A）。
 *
 * <p>三层用途一致：**响应体**、**落库 JSON**、**读回重建**。
 * 同一份 record 既序列化进 {@code job_matches} 的 JSON 列，也直接作为 API 返回，
 * 避免"写入一种形状、读出另一种形状"的漂移。
 *
 * <p>刻意不包含：{@code userId}（身份来自令牌）、任何简历正文全文、任何内部密钥/异常信息。
 * 证据只给**被引用的片段**，不下发整份简历。
 */
public final class MatchViews {

    private MatchViews() {
    }

    /**
     * 证据片段（逐字原文 + 偏移）。
     *
     * <p>{@code claimVersionNo} / {@code claimSourceType} 为 E.10-A 追溯字段：
     * 前者说明"引用的是第几版事实"，后者区分"简历解析出来的"与"用户自己填的"
     * ——不允许把用户陈述冒充简历提取证据。纯简历原文模式下二者为 {@code null}
     * （历史报告同样解码为 {@code null}，向后兼容）。
     */
    public record Evidence(
            String origin,
            String text,
            /** 简历摘录为字符区间；用户陈述类为 null（不在简历正文中，不伪造锚点）。 */
            Integer startOffset,
            Integer endOffset,
            String claimId,
            String claimFamilyId,
            String evidenceId,
            String verificationStatus,
            Integer claimVersionNo,
            String claimSourceType) {

        public static Evidence from(EvidenceExcerpt excerpt) {
            return new Evidence(
                    excerpt.origin().apiValue(), excerpt.text(), excerpt.startOffset(),
                    excerpt.endOffset(), excerpt.claimId(), excerpt.claimFamilyId(),
                    excerpt.evidenceId(), excerpt.verificationStatus(),
                    excerpt.claimVersionNo(), excerpt.claimSourceType());
        }
    }

    /** 单条要求的结果。 */
    public record Requirement(
            String requirementId,
            String category,
            String level,
            String rawText,
            String normalizedText,
            String verdict,
            String explanation,
            String reasonCode,
            List<String> matchedKeywords,
            List<String> missingKeywords,
            List<Evidence> evidence) {

        public static Requirement from(RequirementMatch match) {
            return new Requirement(
                    match.requirement().requirementId(),
                    match.requirement().category().apiValue(),
                    match.requirement().level().apiValue(),
                    match.requirement().rawText(),
                    match.requirement().normalizedText(),
                    match.verdict().dbValue(),
                    match.explanation(),
                    match.reasonCode(),
                    match.matchedKeywords(),
                    match.missingKeywords(),
                    match.evidence().stream().map(Evidence::from).toList());
        }
    }

    /** 维度得分。 */
    public record Dimension(
            String dimension,
            Double score,
            double weight,
            int ratedCount,
            int totalCount,
            int matched,
            int partiallyMatched,
            int notMatched,
            int insufficient,
            int conflicting,
            int evidenceGapCount) {

        public static Dimension from(DimensionScore score) {
            return new Dimension(
                    score.dimension().apiValue(), score.score(), score.weight(),
                    score.ratedCount(), score.totalCount(), score.matched(),
                    score.partiallyMatched(), score.notMatched(), score.insufficient(),
                    score.conflicting(), score.evidenceGapCount());
        }
    }

    /** 未满足的必需条件（硬门槛）。 */
    public record Gate(
            String requirementId,
            String category,
            String rawText,
            String verdict,
            String explanation) {
    }

    /** 报告摘要（E.4-B）：分数之外必须并排呈现的事实。 */
    public record ReportSummary(
            int totalRequirements,
            int evaluatedRequirements,
            int matchedCount,
            int partiallyMatchedCount,
            int notMatchedCount,
            int insufficientEvidenceCount,
            int conflictingEvidenceCount,
            double evidenceCoverage,
            int requiredCount,
            int requiredSatisfiedCount) {

        public static ReportSummary from(MatchSummary summary) {
            return new ReportSummary(
                    summary.totalRequirements(), summary.evaluatedRequirements(),
                    summary.matchedCount(), summary.partiallyMatchedCount(),
                    summary.notMatchedCount(), summary.insufficientEvidenceCount(),
                    summary.conflictingEvidenceCount(), summary.evidenceCoverage(),
                    summary.requiredCount(), summary.requiredSatisfiedCount());
        }
    }

    /** 完整报告。 */
    public record Report(
            String reportVersion,
            long resumeId,
            long resumeVersionId,
            int resumeVersionNo,
            long jobId,
            String jobUpdatedAt,
            String jdTextHash,
            String weightConfigVersion,
            String modelVersion,
            /** 分数；{@code null} 表示"没有可评估要求，无法计算"（不是 0 分）。 */
            BigDecimal scoreTotal,
            String overallVerdict,
            double coverage,
            ReportSummary summary,
            List<Dimension> dimensions,
            List<Requirement> requirements,
            List<String> gaps,
            List<String> recommendations,
            String evidenceSource) {

        public static Report from(MatchReport report) {
            return new Report(
                    report.reportVersion(),
                    report.resumeId(),
                    report.resumeVersionId(),
                    report.resumeVersionNo(),
                    report.jobId(),
                    report.jobUpdatedAt().toString(),
                    report.jdTextHash(),
                    report.weightConfigVersion(),
                    report.modelVersion(),
                    report.scoreTotal(),
                    report.overallVerdict().dbValue(),
                    report.coverage(),
                    ReportSummary.from(report.summary()),
                    report.dimensions().stream().map(Dimension::from).toList(),
                    report.requirements().stream().map(Requirement::from).toList(),
                    report.gaps(),
                    report.recommendations(),
                    report.evidenceSource());
        }
    }

    /**
     * 列表项（不含明细，避免列表接口把整份报告拖出来）。
     *
     * <p><b>E.14 新增展示字段</b>：{@code jobTitle / resumeId / resumeVersionNo / resumeTitle}
     * 都是<b>加性</b>字段，由 {@code MatchNamingService} 按用户读取后填入；
     * 匹配记录本身只保存 id，不含名称（名称会随职位/简历改名而变化，
     * 匹配结论不该因为改名而变）。取不到名称时为 {@code null}——
     * 不显示别人的标题，也不用 id 冒充标题。
     */
    public record Summary(
            long id,
            long jobId,
            /** 职位标题；取不到（已删除/不属于当前用户）时为 null。 */
            String jobTitle,
            /** 简历 id；取不到时为 null。 */
            Long resumeId,
            long resumeVersionId,
            /** 版本号；取不到时为 null（不从 id 推断）。 */
            Integer resumeVersionNo,
            /** 简历标题；取不到时为 null。 */
            String resumeTitle,
            /** 分数；null = 无法计算（不是 0 分）。 */
            BigDecimal scoreTotal,
            String verdict,
            String modelVersion,
            String weightConfigVersion,
            String createdAt) {

        /** 未装配名称的原始视图（名称由 {@code MatchNamingService} 填）。 */
        public static Summary from(JobMatch match, BigDecimal scoreTotal) {
            return new Summary(
                    match.id(), match.jobId(), null, null, match.resumeVersionId(), null, null,
                    scoreTotal, match.verdict().dbValue(), match.modelVersion(),
                    match.weightConfigVersion(), match.createdAt().toString());
        }

        /** 填名称（只替换展示字段，分数与判定原样保留）。 */
        public Summary withNames(String jobTitle, Long resumeId, Integer resumeVersionNo,
                String resumeTitle) {
            return new Summary(id, jobId, jobTitle, resumeId, resumeVersionId, resumeVersionNo,
                    resumeTitle, scoreTotal, verdict, modelVersion, weightConfigVersion, createdAt);
        }
    }

    /** 详情（报告 + 记录元信息 + 展示用名称）。 */
    public record Detail(
            long id,
            long jobId,
            String jobTitle,
            long resumeVersionId,
            String resumeTitle,
            String createdAt,
            Report report) {

        public Detail withNames(String jobTitle, String resumeTitle) {
            return new Detail(id, jobId, jobTitle, resumeVersionId, resumeTitle, createdAt, report);
        }
    }

    /** 分页包络（api-convention §6）。 */
    public record Page(List<Summary> items, int page, int pageSize, long total, int totalPages) {
    }
}
