package com.jobpilot.resume.extract;

import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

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
 *   <li>{@code GET  .../fact-extraction/latest} → 该版本最新任务
 *       （内存实时 + {@code ai_tasks} 历史回放，含摘要与失败原因）；</li>
 *   <li>{@code GET  .../fact-extraction/tasks} → 该版本任务历史
 *       （新→旧，合并内存与已落库历史）；</li>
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

    private final ExtractionHistoryService historyService;

    private final CurrentUserProvider currentUserProvider;

    public FactExtractionController(
            ResumeFactExtractionService extractionService,
            ExtractionHistoryService historyService,
            CurrentUserProvider currentUserProvider) {
        this.extractionService = extractionService;
        this.historyService = historyService;
        this.currentUserProvider = currentUserProvider;
    }

    /**
     * 启动抽取（同步执行，返回终态任务）。
     *
     * <p><b>历史边界（如实声明）</b>：同步任务只写入内存注册表，<b>不写
     * {@code ai_tasks}</b>，因此重启后不可回放。需要跨重启的抽取历史请使用异步端点
     * {@code POST .../fact-extraction/async}。本端点保留用于内部调用与兼容。
     */
    @PostMapping("/api/v1/resumes/{resumeId}/versions/{versionId}/fact-extraction")
    public ApiResponse<TaskView> start(
            @PathVariable("resumeId") long resumeId,
            @PathVariable("versionId") long versionId,
            HttpServletRequest httpRequest) {
        long userId = currentUserProvider.requireCurrentUserId();
        FactExtractionTask task = extractionService.start(userId, resumeId, versionId);
        return ApiResponse.ok(TaskView.from(task, true), RequestIdFilter.currentRequestId(httpRequest));
    }

    /** 该版本最新任务（内存实时任务优先，其次回放持久化历史）。 */
    @GetMapping("/api/v1/resumes/{resumeId}/versions/{versionId}/fact-extraction/latest")
    public ApiResponse<TaskView> latest(
            @PathVariable("resumeId") long resumeId,
            @PathVariable("versionId") long versionId,
            HttpServletRequest httpRequest) {
        long userId = currentUserProvider.requireCurrentUserId();
        List<MergedTask> merged = mergedTasks(userId, versionId);
        if (merged.isEmpty()) {
            throw new BusinessException(ApiErrorCode.EXTRACTION_TASK_NOT_FOUND, null);
        }
        MergedTask latest = merged.get(0);
        return ApiResponse.ok(
                TaskView.from(latest.task(), latest.retryable()),
                RequestIdFilter.currentRequestId(httpRequest));
    }

    /** 该版本任务历史（新→旧；合并内存实时任务与持久化历史）。 */
    @GetMapping("/api/v1/resumes/{resumeId}/versions/{versionId}/fact-extraction/tasks")
    public ApiResponse<List<TaskView>> tasks(
            @PathVariable("resumeId") long resumeId,
            @PathVariable("versionId") long versionId,
            HttpServletRequest httpRequest) {
        long userId = currentUserProvider.requireCurrentUserId();
        List<TaskView> tasks = mergedTasks(userId, versionId).stream()
                .map(item -> TaskView.from(item.task(), item.retryable()))
                .toList();
        return ApiResponse.ok(tasks, RequestIdFilter.currentRequestId(httpRequest));
    }

    /** 按用户查任务（内存实时任务优先，其次回放持久化历史）。 */
    @GetMapping("/api/v1/fact-extraction-tasks/{taskId}")
    public ApiResponse<TaskView> task(
            @PathVariable("taskId") String taskId, HttpServletRequest httpRequest) {
        long userId = currentUserProvider.requireCurrentUserId();
        Optional<FactExtractionTask> live = extractionService.findTask(userId, taskId);
        TaskView view = live.map(task -> TaskView.from(task, true))
                .orElseGet(() -> historyService.findTask(userId, taskId)
                        .map(item -> TaskView.from(item.task(), false))
                        .orElseThrow(() -> new BusinessException(
                                ApiErrorCode.EXTRACTION_TASK_NOT_FOUND, null)));
        return ApiResponse.ok(view, RequestIdFilter.currentRequestId(httpRequest));
    }

    /** 重试失败任务。 */
    @PostMapping("/api/v1/fact-extraction-tasks/{taskId}/retry")
    public ApiResponse<TaskView> retry(
            @PathVariable("taskId") String taskId, HttpServletRequest httpRequest) {
        long userId = currentUserProvider.requireCurrentUserId();
        FactExtractionTask task = extractionService.retry(userId, taskId);
        return ApiResponse.ok(TaskView.from(task, true), RequestIdFilter.currentRequestId(httpRequest));
    }

    /**
     * 抽取质量统计（E.5-E）。
     *
     * <p>合并当前进程任务与 {@code ai_tasks} 已落库历史（同 taskId 以内存为准），
     * jdbc 模式重启后统计不会归零；透明计数，不作为能力宣传或准确率。
     */
    @GetMapping("/api/v1/fact-extraction-tasks/stats")
    public ApiResponse<StatsView> stats(HttpServletRequest httpRequest) {
        long userId = currentUserProvider.requireCurrentUserId();
        ResumeFactExtractionService.QualityStats stats =
                ResumeFactExtractionService.aggregate(mergedAllTasks(userId));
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
    // 内存 + 持久化历史合并
    // ------------------------------------------------------------------

    /**
     * 合并当前进程的实时任务与 {@code ai_tasks} 中已落库的历史（新→旧）。
     *
     * <ul>
     *   <li>同 taskId 以内存为准（内存是实时状态，含 RUNNING 与重试）；</li>
     *   <li>没有抽取任务 id 的持久化失败记录使用合成 id；本进程已有实时任务时跳过，
     *       避免同一失败展示两条（重启后内存为空，历史才回放）；</li>
     *   <li>只有内存任务可重试；回放任务标记 {@code retryable=false}。</li>
     * </ul>
     */
    private List<MergedTask> mergedTasks(long userId, long resumeVersionId) {
        List<FactExtractionTask> live = extractionService.listTasks(userId, resumeVersionId);
        Map<String, MergedTask> byId = new LinkedHashMap<>();
        for (FactExtractionTask task : live) {
            byId.put(task.taskId(), new MergedTask(task, true));
        }
        for (ExtractionHistoryService.PersistedTask item
                : historyService.listTasks(userId, resumeVersionId)) {
            String taskId = item.task().taskId();
            if (byId.containsKey(taskId)) {
                continue;
            }
            if (item.syntheticId() && !live.isEmpty()) {
                continue;
            }
            byId.put(taskId, new MergedTask(item.task(), false));
        }
        List<MergedTask> merged = new ArrayList<>(byId.values());
        merged.sort(Comparator.comparing(
                (MergedTask item) -> item.task().createdAt()).reversed());
        return merged;
    }

    private record MergedTask(FactExtractionTask task, boolean retryable) {
    }

    /**
     * 统计用的全量合并（跨简历版本）：内存实时任务 + {@code ai_tasks} 历史。
     *
     * <p>去重规则与按版本查询一致：同 taskId 以内存为准；合成 id 的持久化失败记录
     * 只在「该版本本进程没有实时任务」时保留，避免与新失败记录重复计数。
     */
    private List<FactExtractionTask> mergedAllTasks(long userId) {
        List<FactExtractionTask> live = extractionService.listAllTasks(userId);
        Map<String, FactExtractionTask> byId = new LinkedHashMap<>();
        for (FactExtractionTask task : live) {
            byId.put(task.taskId(), task);
        }
        for (ExtractionHistoryService.PersistedTask item : historyService.listAll(userId)) {
            String taskId = item.task().taskId();
            if (byId.containsKey(taskId)) {
                continue;
            }
            if (item.syntheticId() && live.stream().anyMatch(
                    task -> task.resumeVersionId() == item.task().resumeVersionId())) {
                continue;
            }
            byId.put(taskId, item.task());
        }
        return List.copyOf(byId.values());
    }

    // ------------------------------------------------------------------
    // 视图
    // ------------------------------------------------------------------

    /** 任务视图（含摘要；摘要只在成功时非空；retryable 表示是否可走内存重试端点）。 */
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
            SummaryView summary,
            boolean retryable) {

        static TaskView from(FactExtractionTask task, boolean retryable) {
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
                    task.createdAt(), task.finishedAt(), summary, retryable);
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
