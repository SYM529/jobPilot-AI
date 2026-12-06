package com.jobpilot.resume.extract;

import java.time.Instant;
import java.util.List;
import java.util.Objects;

/**
 * 一次简历事实抽取任务（E.5-C）。
 *
 * <p><b>任务结构缺口（如实报告）</b>：V1–V14 没有 AI 任务表（冻结 SQL 不得修改），
 * 因此任务状态目前由 {@link ExtractionTaskRegistry} 在<b>进程内存</b>中承载：
 * 重启即丢失历史。这不影响"任务状态查询 / 失败原因 / 重试 / 防重复提交"的
 * 行为正确性，但<b>不具备跨重启持久性</b>——补一张任务表（V15）后整体平移，
 * 本类字段即表字段（见阶段报告"未完成事项"）。
 *
 * <h2>状态机</h2>
 * <pre>
 *   RUNNING ──成功──→ SUCCEEDED
 *      │失败
 *      └──────→ FAILED ──重试──→ RUNNING（仅 FAILED 可重试）
 * </pre>
 *
 * <h2>retryCount 规则（本阶段定义，待验收确认）</h2>
 * <ul>
 *   <li>只统计<b>失败的</b>重试：重试运行成功不计数；</li>
 *   <li>首次运行失败 {@code retryCount = 0}（那是失败，不是"重试失败"）；</li>
 *   <li>每次重试运行失败 {@code retryCount + 1}；</li>
 *   <li>最大失败重试 {@value #MAX_FAILED_RETRIES} 次（现有任务结构无此规则，
 *       本阶段按"创建/查询/重试"闭环需要显式定义并上报）；</li>
 *   <li>正常状态流转（成功/查询）永不增加次数。</li>
 * </ul>
 */
public class FactExtractionTask {

    /** 最大失败重试次数（超过即拒绝再试）。 */
    public static final int MAX_FAILED_RETRIES = 3;

    /** 任务状态。 */
    public enum Status {
        /** 抽取进行中（防重复提交的判定状态）。 */
        RUNNING,
        /** 成功（summary 必有）。 */
        SUCCEEDED,
        /** 失败（failureReason 必有）。 */
        FAILED
    }

    private final String taskId;
    private final long userId;
    private final long resumeId;
    private final long resumeVersionId;
    private final Instant createdAt;

    private Status status = Status.RUNNING;
    private String failureReason;
    private int retryCount;
    private Instant finishedAt;
    private Summary summary;
    /** 本次运行是否是"重试运行"（重试失败时据此 +1，成功时还原）。 */
    private boolean pendingRetry;

    public FactExtractionTask(String taskId, long userId, long resumeId,
            long resumeVersionId, Instant createdAt) {
        if (taskId == null || taskId.isBlank()) {
            throw new IllegalArgumentException("taskId 不能为空白");
        }
        if (userId <= 0 || resumeId <= 0 || resumeVersionId <= 0) {
            throw new IllegalArgumentException("userId/resumeId/resumeVersionId 必须为正整数");
        }
        this.taskId = taskId;
        this.userId = userId;
        this.resumeId = resumeId;
        this.resumeVersionId = resumeVersionId;
        this.createdAt = createdAt;
    }

    /**
     * 成功结果摘要（含"接受/去重/拒绝"三类计数与明细，可追溯；E.5-E 增加质量统计字段）。
     *
     * <h2>统计口径（E.5-E1 固化：互斥分类 + 精确恒等式）</h2>
     * <p>五类计数在<b>同一时点</b>（任务落 SUCCEEDED 时）一次性定格，互斥不重复：
     * <pre>
     *   ① candidateCount = validCount + rejected.size() + batchDuplicateCount
     *      （原始候选 = 通过证据校验 + 证据拒绝 + 批次内重复；三者互斥）
     *   ② validCount = createdCount + duplicateSkippedCount
     *      （通过校验 = 实际创建 + 事实库同内容去重跳过；成功任务内恒等）
     *   ③ 失败任务没有 summary：createdCount 视为 0（整批事务回滚，零落库）；
     *      "入库失败"是<b>任务级</b>计数（failedCount / retryFailures），不是候选级——
     *      证据拒绝不入库失败、去重跳过不算创建。
     * </pre>
     * <p>其它语义：任务 SUCCEEDED 表示<b>流程完成</b>，不是"全部候选入库成功"
     * （部分候选被拒绝/去重属正常结果，逐项见 rejected/created 明细）；
     * retryCount 只统计失败重试；统计不含简历正文，不做准确率宣传。
     *
     * @param extractorVersion      抽取器版本
     * @param modelStatus           真实模型接入状态（NOT_CONFIGURED 等）
     * @param realModel             是否大模型产出
     * @param inputTextLength       输入简历文本长度（字符数；统计用，不含正文内容）
     * @param candidateCount        抽取候选总数
     * @param validCount            通过证据校验的候选数
     * @param createdCount          实际创建的 Claim 数
     * @param duplicateSkippedCount 事实库已存在同内容而被跳过的数
     * @param batchDuplicateCount   同批次内重复候选数
     * @param rejected              被校验层拒绝的候选（无可靠原文证据，不入库）
     * @param created               已创建的候选事实（needs_review，待人工审核）
     */
    public record Summary(
            String extractorVersion,
            String modelStatus,
            boolean realModel,
            int inputTextLength,
            int candidateCount,
            int validCount,
            int createdCount,
            int duplicateSkippedCount,
            int batchDuplicateCount,
            List<RejectedCandidate> rejected,
            List<CreatedFact> created) {
    }

    /** 被拒绝的候选（保留原样供前端明示"无可靠原文证据"）。 */
    public record RejectedCandidate(
            String category, String factText, String evidenceText, String reason) {
    }

    /** 已创建的候选事实（含证据与定位，供前端逐条审核）。 */
    public record CreatedFact(
            String claimId,
            String claimFamilyId,
            String claimType,
            String claimText,
            String verificationStatus,
            String evidenceId,
            String evidenceText,
            com.jobpilot.claim.domain.ClaimLocator locator) {
    }

    // ------------------------------------------------------------------
    // 状态流转（由 Registry 统一调用，保证并发安全）
    // ------------------------------------------------------------------

    void markSucceeded(Summary summary, Instant at) {
        if (this.status != Status.RUNNING) {
            throw new IllegalStateException("只有进行中的任务可以标记成功");
        }
        this.status = Status.SUCCEEDED;
        this.summary = Objects.requireNonNull(summary, "summary 不能为 null");
        this.finishedAt = at;
        this.pendingRetry = false;
    }

    void markFailed(String reason, Instant at) {
        if (this.status != Status.RUNNING) {
            throw new IllegalStateException("只有进行中的任务可以标记失败");
        }
        this.status = Status.FAILED;
        this.failureReason = reason == null || reason.isBlank() ? "unknown" : reason;
        this.finishedAt = at;
        if (this.pendingRetry) {
            // 只统计失败重试：重试运行失败才计数
            this.retryCount++;
            this.pendingRetry = false;
        }
    }

    void beginRetry() {
        if (this.status != Status.FAILED) {
            throw new IllegalStateException("只有失败的任务可以重试");
        }
        this.status = Status.RUNNING;
        this.failureReason = null;
        this.finishedAt = null;
        this.summary = null;
        this.pendingRetry = true;
    }

    // ------------------------------------------------------------------
    // 只读访问
    // ------------------------------------------------------------------

    public String taskId() {
        return taskId;
    }

    public long userId() {
        return userId;
    }

    public long resumeId() {
        return resumeId;
    }

    public long resumeVersionId() {
        return resumeVersionId;
    }

    public Instant createdAt() {
        return createdAt;
    }

    public Status status() {
        return status;
    }

    public String failureReason() {
        return failureReason;
    }

    public int retryCount() {
        return retryCount;
    }

    public Instant finishedAt() {
        return finishedAt;
    }

    public Summary summary() {
        return summary;
    }
}
