package com.jobpilot.resume.extract;

import java.time.Instant;
import java.util.List;

import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RestController;

import com.jobpilot.common.api.ApiErrorCode;
import com.jobpilot.common.api.ApiResponse;
import com.jobpilot.common.exception.BusinessException;
import com.jobpilot.common.web.RequestIdFilter;
import com.jobpilot.user.service.CurrentUserProvider;

import jakarta.servlet.http.HttpServletRequest;

/**
 * 简历事实抽取端点（E.5-C）。
 *
 * <ul>
 *   <li>{@code POST /api/v1/resumes/{resumeId}/versions/{versionId}/fact-extraction}
 *       → 启动抽取（同步执行；同一版本已有 RUNNING 任务 → 409 40907）；</li>
 *   <li>{@code GET  .../fact-extraction/latest} → 该版本最新任务（含摘要与失败原因）；</li>
 *   <li>{@code GET  .../fact-extraction/tasks} → 该版本任务历史（新→旧，可追溯）；</li>
 *   <li>{@code GET  /api/v1/fact-extraction-tasks/{taskId}} → 按用户查任务；</li>
 *   <li>{@code POST /api/v1/fact-extraction-tasks/{taskId}/retry} → 重试失败任务
 *       （只允许 FAILED；失败重试上限 3 次，超出 422 42205）。</li>
 * </ul>
 *
 * <p><b>安全</b>：userId 只来自 {@link CurrentUserProvider}；任务与简历版本
 * 都按用户隔离，跨用户统一 404（不区分"不存在"与"不属于你"）。
 *
 * <p><b>如实呈现</b>：任务摘要带 {@code modelStatus}（NOT_CONFIGURED）与
 * {@code realModel=false}——前端据此明示"规则基线抽取，真实模型未接入"，
 * 不允许把规则抽取渲染成 AI 大模型能力。被校验层拒绝的候选单独列出
 * （"无可靠原文证据"），它们没有创建事实、永远不会进入匹配。
 */
@RestController
public class FactExtractionController {

    private final ResumeFactExtractionService extractionService;

    private final CurrentUserProvider currentUserProvider;

    public FactExtractionController(
            ResumeFactExtractionService extractionService,
            CurrentUserProvider currentUserProvider) {
        this.extractionService = extractionService;
        this.currentUserProvider = currentUserProvider;
    }

    /** 启动抽取（同步执行，返回终态任务）。 */
    @PostMapping("/api/v1/resumes/{resumeId}/versions/{versionId}/fact-extraction")
    public ApiResponse<TaskView> start(
            @PathVariable("resumeId") long resumeId,
            @PathVariable("versionId") long versionId,
            HttpServletRequest httpRequest) {
        long userId = currentUserProvider.requireCurrentUserId();
        FactExtractionTask task = extractionService.start(userId, resumeId, versionId);
        return ApiResponse.ok(TaskView.from(task), RequestIdFilter.currentRequestId(httpRequest));
    }

    /** 该版本最新任务。 */
    @GetMapping("/api/v1/resumes/{resumeId}/versions/{versionId}/fact-extraction/latest")
    public ApiResponse<TaskView> latest(
            @PathVariable("resumeId") long resumeId,
            @PathVariable("versionId") long versionId,
            HttpServletRequest httpRequest) {
        long userId = currentUserProvider.requireCurrentUserId();
        FactExtractionTask task = extractionService.latestTask(userId, versionId)
                .orElseThrow(() -> new BusinessException(ApiErrorCode.EXTRACTION_TASK_NOT_FOUND, null));
        return ApiResponse.ok(TaskView.from(task), RequestIdFilter.currentRequestId(httpRequest));
    }

    /** 该版本任务历史（新→旧）。 */
    @GetMapping("/api/v1/resumes/{resumeId}/versions/{versionId}/fact-extraction/tasks")
    public ApiResponse<List<TaskView>> tasks(
            @PathVariable("resumeId") long resumeId,
            @PathVariable("versionId") long versionId,
            HttpServletRequest httpRequest) {
        long userId = currentUserProvider.requireCurrentUserId();
        List<TaskView> tasks = extractionService.listTasks(userId, versionId)
                .stream().map(TaskView::from).toList();
        return ApiResponse.ok(tasks, RequestIdFilter.currentRequestId(httpRequest));
    }

    /** 按用户查任务。 */
    @GetMapping("/api/v1/fact-extraction-tasks/{taskId}")
    public ApiResponse<TaskView> task(
            @PathVariable("taskId") String taskId, HttpServletRequest httpRequest) {
        long userId = currentUserProvider.requireCurrentUserId();
        FactExtractionTask task = extractionService.findTask(userId, taskId)
                .orElseThrow(() -> new BusinessException(ApiErrorCode.EXTRACTION_TASK_NOT_FOUND, null));
        return ApiResponse.ok(TaskView.from(task), RequestIdFilter.currentRequestId(httpRequest));
    }

    /** 重试失败任务。 */
    @PostMapping("/api/v1/fact-extraction-tasks/{taskId}/retry")
    public ApiResponse<TaskView> retry(
            @PathVariable("taskId") String taskId, HttpServletRequest httpRequest) {
        long userId = currentUserProvider.requireCurrentUserId();
        FactExtractionTask task = extractionService.retry(userId, taskId);
        return ApiResponse.ok(TaskView.from(task), RequestIdFilter.currentRequestId(httpRequest));
    }

    /**
     * 抽取质量统计（E.5-E）。
     *
     * <p>只聚合当前内存中的任务历史（重启丢失、容量上限内），如实声明口径；
     * 透明计数，不作为能力宣传或准确率。
     */
    @GetMapping("/api/v1/fact-extraction-tasks/stats")
    public ApiResponse<StatsView> stats(HttpServletRequest httpRequest) {
        long userId = currentUserProvider.requireCurrentUserId();
        ResumeFactExtractionService.QualityStats stats = extractionService.qualityStats(userId);
        return ApiResponse.ok(
                new StatsView(
                        stats.taskCount(), stats.succeededCount(), stats.failedCount(),
                        stats.retryFailures(),
                        stats.byExtractor().stream()
                                .map(item -> new ExtractorStatsView(
                                        item.extractorVersion(), item.taskCount(),
                                        item.candidateCount(), item.validCount(),
                                        item.rejectedCount(), item.createdCount()))
                                .toList()),
                RequestIdFilter.currentRequestId(httpRequest));
    }

    // ------------------------------------------------------------------
    // 视图
    // ------------------------------------------------------------------

    /** 任务视图（含摘要；摘要只在成功时非空）。 */
    public record TaskView(
            String taskId,
            long resumeId,
            long resumeVersionId,
            String status,
            String failureReason,
            int retryCount,
            int maxFailedRetries,
            Instant createdAt,
            Instant finishedAt,
            SummaryView summary) {

        static TaskView from(FactExtractionTask task) {
            SummaryView summary = task.summary() == null
                    ? null
                    : new SummaryView(
                            task.summary().extractorVersion(),
                            task.summary().modelStatus(),
                            task.summary().realModel(),
                            task.summary().inputTextLength(),
                            task.summary().candidateCount(),
                            task.summary().validCount(),
                            task.summary().createdCount(),
                            task.summary().duplicateSkippedCount(),
                            task.summary().batchDuplicateCount(),
                            task.summary().rejected().stream()
                                    .map(item -> new RejectedView(
                                            item.category(), item.factText(),
                                            item.evidenceText(), item.reason()))
                                    .toList(),
                            task.summary().created().stream()
                                    .map(fact -> new CreatedView(
                                            fact.claimId(), fact.claimFamilyId(),
                                            fact.claimType(), fact.claimText(),
                                            fact.verificationStatus(),
                                            fact.evidenceId(), fact.evidenceText(),
                                            fact.locator() == null ? null : new LocatorView(
                                                    fact.locator().page(),
                                                    fact.locator().paragraph(),
                                                    fact.locator().charStart(),
                                                    fact.locator().charEnd())))
                                    .toList());
            return new TaskView(
                    task.taskId(), task.resumeId(), task.resumeVersionId(),
                    task.status().name(), task.failureReason(),
                    task.retryCount(), FactExtractionTask.MAX_FAILED_RETRIES,
                    task.createdAt(), task.finishedAt(), summary);
        }
    }

    /** 成功摘要视图。 */
    public record SummaryView(
            String extractorVersion,
            String modelStatus,
            boolean realModel,
            int inputTextLength,
            int candidateCount,
            int validCount,
            int createdCount,
            int duplicateSkippedCount,
            int batchDuplicateCount,
            List<RejectedView> rejected,
            List<CreatedView> created) {
    }

    /** 被拒绝的候选（无可靠原文证据，未入库、永不进入匹配）。 */
    public record RejectedView(
            String category, String factText, String evidenceText, String reason) {
    }

    /** 已创建的候选事实（needs_review，待人工审核）。 */
    public record CreatedView(
            String claimId,
            String claimFamilyId,
            String claimType,
            String claimText,
            String verificationStatus,
            String evidenceId,
            String evidenceText,
            LocatorView locator) {
    }

    /** 定位视图（与 claim locator JSON 键一致；{@code paragraph} 1-based，可为 null；E.9-R1 / R2）。 */
    public record LocatorView(Integer page, Integer paragraph, int charStart, int charEnd) {
    }

    /** 质量统计视图（口径见服务层；透明计数，非准确率）。 */
    public record StatsView(
            int taskCount,
            int succeededCount,
            int failedCount,
            int retryFailures,
            List<ExtractorStatsView> byExtractor) {
    }

    /** 按抽取器版本的计数视图。 */
    public record ExtractorStatsView(
            String extractorVersion,
            int taskCount,
            int candidateCount,
            int validCount,
            int rejectedCount,
            int createdCount) {
    }
}
