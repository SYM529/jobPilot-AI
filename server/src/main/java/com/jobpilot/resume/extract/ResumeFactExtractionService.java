package com.jobpilot.resume.extract;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.transaction.annotation.Transactional;

import com.jobpilot.claim.domain.ClaimLocator;
import com.jobpilot.claim.service.ClaimService;
import com.jobpilot.common.api.ApiErrorCode;
import com.jobpilot.common.exception.BusinessException;
import com.jobpilot.resume.domain.ResumeVersion;
import com.jobpilot.resume.repository.ResumeVersionRepository;

/**
 * 简历事实抽取编排服务（E.5-C）。
 *
 * <h2>编排顺序（每一步失败都不留下半成品）</h2>
 * <ol>
 *   <li>校验简历版本归属（404 40404）——用户与简历版本强绑定；</li>
 *   <li>防重复提交：同一用户同一版本已有 RUNNING 任务 → 409 40907；</li>
 *   <li>创建 RUNNING 任务（内存实时记录；异步历史由 {@code ai_tasks} 回放）；</li>
 *   <li>调抽取器（内部 AI 服务，HMAC；未配置如实失败 {@code not_configured}）；</li>
 *   <li>独立校验层逐条核验（偏移/逐字/段落/类别）；</li>
 *   <li>整批事务入库（{@link ClaimService#submitExtractedCandidates}）：
 *       AI_EXTRACTED + needs_review + 摘录证据；任何失败整体回滚；</li>
 *   <li>任务落 SUCCEEDED/FAILED，摘要含接受/去重/拒绝三类计数与明细。</li>
 * </ol>
 *
 * <p><b>规则重申</b>：被校验层拒绝的候选不创建 Claim（"无可靠原文证据"
 * 只进摘要明细）；重复候选跳过不报错；确认/拒绝仍走用户动作端点，
 * AI 不能把候选置为 verified；pending_identity 与 D-1 规则不因本服务改变。
 */
public class ResumeFactExtractionService {

    private static final Logger log = LoggerFactory.getLogger(ResumeFactExtractionService.class);

    private final ResumeVersionRepository versions;

    private final ResumeFactExtractor extractor;

    private final ExtractionTaskRegistry registry;

    private final ClaimService claimService;

    public ResumeFactExtractionService(
            ResumeVersionRepository versions,
            ResumeFactExtractor extractor,
            ExtractionTaskRegistry registry,
            ClaimService claimService) {
        this.versions = Objects.requireNonNull(versions, "versions 不能为 null");
        this.extractor = Objects.requireNonNull(extractor, "extractor 不能为 null");
        this.registry = Objects.requireNonNull(registry, "registry 不能为 null");
        this.claimService = Objects.requireNonNull(claimService, "claimService 不能为 null");
    }

    /** 启动一次抽取（同步执行；确定性抽取器耗时与文本同阶）。 */
    public FactExtractionTask start(long userId, long resumeId, long resumeVersionId) {
        ResumeVersion version = requireVersion(userId, resumeId, resumeVersionId);
        FactExtractionTask task = registry.createIfAbsent(userId, resumeId, resumeVersionId)
                .orElseThrow(() -> new BusinessException(ApiErrorCode.EXTRACTION_TASK_CONFLICT,
                        "该简历版本已有进行中的抽取任务，请稍后查看结果"));
        run(task, version);
        return task;
    }

    /** 重试一次失败任务（只允许 FAILED；失败重试次数有上限）。 */
    public FactExtractionTask retry(long userId, String taskId) {
        FactExtractionTask task = registry.find(userId, taskId)
                .orElseThrow(() -> new BusinessException(ApiErrorCode.EXTRACTION_TASK_NOT_FOUND, null));
        if (task.status() != FactExtractionTask.Status.FAILED) {
            throw new BusinessException(ApiErrorCode.EXTRACTION_TASK_CONFLICT,
                    "只有失败的任务可以重试，当前状态：" + task.status());
        }
        if (task.retryCount() >= FactExtractionTask.MAX_FAILED_RETRIES) {
            throw new BusinessException(ApiErrorCode.EXTRACTION_RETRY_EXHAUSTED, null);
        }
        ResumeVersion version = requireVersion(userId, task.resumeId(), task.resumeVersionId());
        if (registry.hasActive(userId, task.resumeVersionId())) {
            throw new BusinessException(ApiErrorCode.EXTRACTION_TASK_CONFLICT, null);
        }
        registry.beginRetry(task);
        run(task, version);
        return task;
    }

    /** 按用户查任务（跨用户不可达）。 */
    public Optional<FactExtractionTask> findTask(long userId, String taskId) {
        return registry.find(userId, taskId);
    }

    /** 某简历版本的任务历史（新→旧）。 */
    public List<FactExtractionTask> listTasks(long userId, long resumeVersionId) {
        return registry.listForVersion(userId, resumeVersionId);
    }

    /** 某简历版本的最新任务。 */
    public Optional<FactExtractionTask> latestTask(long userId, long resumeVersionId) {
        return registry.latestForVersion(userId, resumeVersionId);
    }

    /** 该用户当前进程的全部任务（新→旧；质量统计与 `ai_tasks` 历史合并用）。 */
    public List<FactExtractionTask> listAllTasks(long userId) {
        return registry.listAll(userId);
    }

    /**
     * 抽取质量统计（E.5-E）。
     *
     * <p><b>口径（透明计数，不加权、不宣传准确率）</b>：
     * 只聚合当前进程内存中的任务；调用方（控制器）会先与
     * {@code ai_tasks} 回放历史合并再调用 {@link #aggregate(List)}——
     * 这样 jdbc 模式重启后统计不会归零。按抽取器版本分组统计原始候选、
     * 通过校验、拒绝、重复跳过、实际创建——<b>拒绝不是成功、跳过不是新建</b>，
     * 五类数字分开呈现；没有人工标注样本，不声称准确率。
     * 该结构即为"版本对比基础"：真实模型接入后按同一口径追加分组即可。
     */
    public QualityStats qualityStats(long userId) {
        return aggregate(registry.listAll(userId));
    }

    /** 聚合一组任务（内存实时 + 已落库历史），口径与 {@link #qualityStats(long)} 一致。 */
    public static QualityStats aggregate(List<FactExtractionTask> tasks) {
        int succeeded = 0;
        int failed = 0;
        int retryFailures = 0;
        Map<String, int[]> byExtractor = new java.util.LinkedHashMap<>();
        for (FactExtractionTask task : tasks) {
            if (task.status() == FactExtractionTask.Status.FAILED) {
                failed++;
                retryFailures += task.retryCount();
                continue;
            }
            if (task.status() != FactExtractionTask.Status.SUCCEEDED || task.summary() == null) {
                continue;
            }
            succeeded++;
            FactExtractionTask.Summary summary = task.summary();
            int[] counts = byExtractor.computeIfAbsent(
                    summary.extractorVersion() == null ? "unknown" : summary.extractorVersion(),
                    key -> new int[5]);
            // [任务数, 原始候选, 通过校验, 拒绝, 实际创建]；重复跳过 = 候选-通过-拒绝（批次内重复）单列
            counts[0]++;
            counts[1] += summary.candidateCount();
            counts[2] += summary.validCount();
            counts[3] += summary.rejected().size();
            counts[4] += summary.createdCount();
        }
        List<ExtractorStats> extractors = new ArrayList<>();
        for (Map.Entry<String, int[]> entry : byExtractor.entrySet()) {
            int[] counts = entry.getValue();
            extractors.add(new ExtractorStats(
                    entry.getKey(), counts[0], counts[1], counts[2], counts[3], counts[4]));
        }
        return new QualityStats(tasks.size(), succeeded, failed, retryFailures, List.copyOf(extractors));
    }

    /**
     * 质量统计视图。
     *
     * @param taskCount     参与统计的任务总数（内存实时 + 已落库历史）
     * @param succeededCount 成功任务数
     * @param failedCount   失败任务数
     * @param retryFailures 失败重试累计次数
     * @param byExtractor   按抽取器版本的计数（透明计数，非准确率）
     */
    public record QualityStats(
            int taskCount,
            int succeededCount,
            int failedCount,
            int retryFailures,
            List<ExtractorStats> byExtractor) {
    }

    /**
     * 单个抽取器版本的累计计数（候选 = 通过校验 + 拒绝；通过校验 = 创建 + 库内去重跳过）。
     */
    public record ExtractorStats(
            String extractorVersion,
            int taskCount,
            int candidateCount,
            int validCount,
            int rejectedCount,
            int createdCount) {
    }

    // ------------------------------------------------------------------
    // 内部
    // ------------------------------------------------------------------

    private ResumeVersion requireVersion(long userId, long resumeId, long resumeVersionId) {
        return versions.findByIdAndResumeAndUser(resumeVersionId, resumeId, userId)
                .orElseThrow(() -> new BusinessException(ApiErrorCode.RESUME_VERSION_NOT_FOUND, null));
    }

    private void run(FactExtractionTask task, ResumeVersion version) {
        try {
            ResumeFactExtractor.ExtractionOutcome outcome =
                    extractor.extract(task.userId(), version.content());
            if (outcome.failureReason() != null) {
                registry.markFailed(task, outcome.failureReason());
                return;
            }
            FactCandidateValidator.Report report =
                    FactCandidateValidator.validate(outcome.candidates(), version.content());

            List<ClaimService.ExtractedCandidate> commands = new ArrayList<>();
            for (FactCandidateValidator.Validated entry : report.valid()) {
                ResumeFactExtractor.FactCandidate candidate = entry.candidate();
                commands.add(new ClaimService.ExtractedCandidate(
                        entry.claimType(),
                        candidate.factText(),
                        candidate.confidence(),
                        version.id(),
                        candidate.evidenceText(),
                        new ClaimLocator(candidate.page(), candidate.paragraph(),
                                candidate.startOffset(), candidate.endOffset())));
            }
            // 整批一个事务：任何一条失败整体回滚，不留半成品
            List<ClaimService.CreatedFact> created =
                    claimService.submitExtractedCandidates(task.userId(), commands);
            int duplicateSkipped = report.valid().size() - created.size();

            List<FactExtractionTask.RejectedCandidate> rejected = new ArrayList<>();
            for (FactCandidateValidator.Rejected item : report.rejected()) {
                String category = item.candidate() == null ? null : item.candidate().category();
                String factText = item.candidate() == null ? null : item.candidate().factText();
                String evidenceText = item.candidate() == null ? null : item.candidate().evidenceText();
                rejected.add(new FactExtractionTask.RejectedCandidate(
                        category, factText, evidenceText, item.reason()));
            }
            registry.markSucceeded(task, new FactExtractionTask.Summary(
                    outcome.extractorVersion(),
                    outcome.modelStatus(),
                    outcome.realModel(),
                    version.content().length(),
                    report.totalCount(),
                    report.valid().size(),
                    created.size(),
                    duplicateSkipped,
                    report.duplicatesInBatch(),
                    List.copyOf(rejected),
                    created.stream()
                            .map(fact -> new FactExtractionTask.CreatedFact(
                                    fact.claimId(), fact.claimFamilyId(), fact.claimType(),
                                    fact.claimText(), fact.verificationStatus(),
                                    fact.evidenceId(), fact.evidenceText(), fact.locator()))
                            .toList()));
        } catch (RuntimeException ex) {
            // 事务已回滚（submitExtractedCandidates 的 @Transactional）：
            // 任务如实失败，服务端只记异常类型，不落简历正文
            log.warn("fact extraction task failed: taskId={} exception={}",
                    task.taskId(), ex.getClass().getSimpleName());
            registry.markFailed(task, "internal_error");
        }
    }
}
