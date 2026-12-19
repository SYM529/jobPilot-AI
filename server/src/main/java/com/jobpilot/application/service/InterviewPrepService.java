package com.jobpilot.application.service;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import com.jobpilot.application.domain.Application;
import com.jobpilot.application.repository.ApplicationRepository;
import com.jobpilot.claim.service.ClaimService;
import com.jobpilot.common.api.ApiErrorCode;
import com.jobpilot.common.exception.BusinessException;
import com.jobpilot.job.domain.Job;
import com.jobpilot.job.repository.JobRepository;
import com.jobpilot.match.api.MatchViews;
import com.jobpilot.match.domain.JobMatch;
import com.jobpilot.match.repository.JobMatchRepository;
import com.jobpilot.match.service.MatchReportCodec;

/**
 * 面试准备（P1-4）：基于<b>已确认事实</b>与<b>既有匹配报告</b>生成确定性的面试问答草稿。
 *
 * <p><b>只读、确定性、不伪造</b>：
 * <ul>
 *   <li>数据源：申请 → 职位 → 该职位最新匹配报告（MatchReportCodec 解码）+
 *       可用事实（{@link ClaimService#factsForGeneration}，与材料生成同一套准入）；</li>
 *   <li>命中（matched/partially_matched）的要求 → "事实支撑题"：附可引用事实原文
 *       （与报告证据同源，claimId 可追溯）+ STAR 组织提示；</li>
 *   <li>未命中的要求 → "差距题"：如实说明无已确认事实支撑，提示诚实回应或准备真实补充；</li>
 *   <li><b>不编造经历</b>：所有文本由要求原文与事实原文拼接，提示语只给方法不给虚构事实。</li>
 * </ul>
 */
public class InterviewPrepService {

    private final ApplicationRepository applications;
    private final JobRepository jobs;
    private final JobMatchRepository matches;
    private final MatchReportCodec codec;
    private final ClaimService claimService;

    public InterviewPrepService(
            ApplicationRepository applications,
            JobRepository jobs,
            JobMatchRepository matches,
            MatchReportCodec codec,
            ClaimService claimService) {
        this.applications = applications;
        this.jobs = jobs;
        this.matches = matches;
        this.codec = codec;
        this.claimService = claimService;
    }

    /** 一条事实片段（claimId 可空——纯简历摘录证据没有 Claim ID）。 */
    public record FactSnippet(String claimId, String text) {
    }

    /** 一道面试准备题。{@code kind}: fact_based | gap。 */
    public record QuestionItem(
            String requirementId,
            String category,
            String level,
            String requirementText,
            String verdict,
            List<String> matchedKeywords,
            List<FactSnippet> facts,
            String question,
            String starHint,
            String kind) {
    }

    /** 面试准备结果（只读视图，不落库、不改任何状态）。 */
    public record InterviewPrep(
            long applicationId,
            long jobId,
            String jobTitle,
            String company,
            Long matchId,
            String verdict,
            String scoreText,
            int questionCount,
            int factBasedCount,
            int gapCount,
            List<QuestionItem> questions,
            String notice) {
    }

    /** 读取最新匹配报告 + 已确认事实，生成面试准备。 */
    public InterviewPrep prepare(long userId, long applicationId) {
        Application application = applications.findByIdAndUserId(applicationId, userId)
                .orElseThrow(() -> new BusinessException(ApiErrorCode.APPLICATION_NOT_FOUND, null));
        Job job = jobs.findByIdAndUserId(application.jobId(), userId)
                .orElseThrow(() -> new BusinessException(ApiErrorCode.JOB_NOT_FOUND, null));

        List<JobMatch> latest = matches.findByUserId(
                userId, new JobMatchRepository.Query(application.jobId(), 1, 1)).items();
        if (latest.isEmpty()) {
            throw new BusinessException(ApiErrorCode.MATCH_NOT_FOUND, null);
        }
        JobMatch match = latest.get(0);
        MatchViews.Report report = codec.decode(match);
        List<ClaimService.AdmittedFact> facts =
                claimService.factsForGeneration(userId, application.resumeVersionId());
        return build(application.id(), job.id(), job.title(), job.company(), match.id(), report, facts);
    }

    /** 纯函数：由已加载数据构造结果（便于单测，不触达 IO）。 */
    public static InterviewPrep build(
            long applicationId, long jobId, String jobTitle, String company,
            long matchId, MatchViews.Report report, List<ClaimService.AdmittedFact> facts) {
        Map<String, String> claimTextById = new LinkedHashMap<>();
        for (ClaimService.AdmittedFact fact : facts) {
            claimTextById.put(fact.claim().claimId(), fact.claim().claimText());
        }

        List<QuestionItem> factBased = new ArrayList<>();
        List<QuestionItem> gaps = new ArrayList<>();
        for (MatchViews.Requirement req : report.requirements()) {
            List<FactSnippet> snippets = new ArrayList<>();
            for (MatchViews.Evidence ev : req.evidence()) {
                String claimId = ev.claimId();
                String text = claimId != null && claimTextById.containsKey(claimId)
                        ? claimTextById.get(claimId) : ev.text();
                if (text != null && !text.isBlank()) {
                    snippets.add(new FactSnippet(claimId, text));
                }
            }
            boolean hit = snippets.size() > 0
                    && ("matched".equals(req.verdict()) || "partially_matched".equals(req.verdict()));
            if (hit) {
                String firstFact = snippets.get(0).text();
                factBased.add(new QuestionItem(
                        req.requirementId(), req.category(), req.level(), req.rawText(),
                        req.verdict(), req.matchedKeywords(), List.copyOf(snippets),
                        "请结合你的真实经历说明：" + req.rawText(),
                        "围绕已确认事实「" + firstFact + "」按 STAR 组织：情境 / 任务 / 行动 / 结果。"
                                + "只使用你确认过的事实，不要补造细节。",
                        "fact_based"));
            } else {
                gaps.add(new QuestionItem(
                        req.requirementId(), req.category(), req.level(), req.rawText(),
                        req.verdict(), req.matchedKeywords(), List.of(),
                        "如果面试官问到「" + req.rawText() + "」，你如何回应？",
                        "目前没有已确认事实支撑这一项：如实说明你的了解或未涉及，"
                                + "可在面试前准备一句真实补充（不要编造经历）。",
                        "gap"));
            }
        }
        List<QuestionItem> ordered = new ArrayList<>(factBased);
        ordered.addAll(gaps);

        String scoreText = report.scoreTotal() == null
                ? "无法计算" : report.scoreTotal().stripTrailingZeros().toPlainString();
        return new InterviewPrep(
                applicationId, jobId, jobTitle, company,
                matchId, report.overallVerdict(), scoreText,
                ordered.size(), factBased.size(), gaps.size(), List.copyOf(ordered),
                "本面试准备由规则基于已确认事实与既有匹配报告生成，仅作准备提示；"
                        + "不改写事实、不新增事实、不修改任何材料与状态。");
    }
}
