package com.jobpilot.resume.extract;

import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

/**
 * 抽取任务注册表（E.5-C，<b>进程内存实现</b>）。
 *
 * <p><b>定位</b>：V21 已建 {@code ai_tasks}，但本注册表仍是<b>当前进程</b>的实时记录：
 * 承载"创建/查询/重试/防重复提交"与同步端点的任务。异步抽取完成后的历史由
 * {@link ExtractionHistoryService} 从 {@code ai_tasks.result_json} 回放，
 * 二者由控制器按 taskId 合并（同 id 以内存为准）。
 *
 * <h2>防并发重复提交</h2>
 * <p>{@link #createIfAbsent} 在同一把锁内完成"查活跃 + 建任务"，
 * 两个并发请求只有一个能创建成功，另一个得到空——不会出现两个
 * RUNNING 任务对同一简历版本重复抽取、重复建 Claim。
 *
 * <h2>隔离与追溯</h2>
 * <ul>
 *   <li>所有查询带 {@code userId}：跨用户读任务在接口层不可达；</li>
 *   <li>每用户保留最近 {@value #MAX_HISTORY_PER_USER} 条任务——这是<b>内存实时记录的
 *       容量上限，不是业务规则</b>；跨重启历史由 {@link ExtractionHistoryService}
 *       从 {@code ai_tasks} 回放，不受该上限约束。</li>
 * </ul>
 */
public final class ExtractionTaskRegistry {

    /** 每用户保留的任务历史上限。 */
    private static final int MAX_HISTORY_PER_USER = 50;

    private final Clock clock;

    /** userId → (taskId → task)；LinkedHashMap 保持插入序（旧→新）。 */
    private final Map<Long, LinkedHashMap<String, FactExtractionTask>> byUser =
            new LinkedHashMap<>();

    public ExtractionTaskRegistry(Clock clock) {
        this.clock = java.util.Objects.requireNonNull(clock, "clock 不能为 null");
    }

    /**
     * 原子地"检查活跃任务 + 创建新任务"。
     *
     * @return 新任务；同一用户同一简历版本已有 RUNNING 任务时返回空（防重复提交）
     */
    public synchronized Optional<FactExtractionTask> createIfAbsent(
            long userId, long resumeId, long resumeVersionId) {
        LinkedHashMap<String, FactExtractionTask> tasks =
                byUser.computeIfAbsent(userId, key -> new LinkedHashMap<>());
        boolean hasActive = tasks.values().stream()
                .anyMatch(task -> task.resumeVersionId() == resumeVersionId
                        && task.status() == FactExtractionTask.Status.RUNNING);
        if (hasActive) {
            return Optional.empty();
        }
        FactExtractionTask task = new FactExtractionTask(
                "fet_" + UUID.randomUUID().toString().replace("-", "").substring(0, 16),
                userId, resumeId, resumeVersionId, clock.instant());
        tasks.put(task.taskId(), task);
        trimHistory(tasks);
        return Optional.of(task);
    }

    /** 该用户该简历版本是否已有进行中的任务。 */
    public synchronized boolean hasActive(long userId, long resumeVersionId) {
        LinkedHashMap<String, FactExtractionTask> tasks = byUser.get(userId);
        return tasks != null && tasks.values().stream()
                .anyMatch(task -> task.resumeVersionId() == resumeVersionId
                        && task.status() == FactExtractionTask.Status.RUNNING);
    }

    /** 按用户查任务（跨用户不可达）。 */
    public synchronized Optional<FactExtractionTask> find(long userId, String taskId) {
        LinkedHashMap<String, FactExtractionTask> tasks = byUser.get(userId);
        if (tasks == null || taskId == null) {
            return Optional.empty();
        }
        return Optional.ofNullable(tasks.get(taskId));
    }

    /** 某简历版本的任务历史（新→旧）。 */
    public synchronized List<FactExtractionTask> listForVersion(long userId, long resumeVersionId) {
        LinkedHashMap<String, FactExtractionTask> tasks = byUser.get(userId);
        if (tasks == null) {
            return List.of();
        }
        List<FactExtractionTask> newestFirst = new ArrayList<>();
        for (FactExtractionTask task : tasks.values()) {
            if (task.resumeVersionId() == resumeVersionId) {
                newestFirst.add(task);
            }
        }
        java.util.Collections.reverse(newestFirst);
        return List.copyOf(newestFirst);
    }

    /** 某简历版本的最新任务（无则空）。 */
    public synchronized Optional<FactExtractionTask> latestForVersion(long userId, long resumeVersionId) {
        List<FactExtractionTask> all = listForVersion(userId, resumeVersionId);
        return all.isEmpty() ? Optional.empty() : Optional.of(all.get(0));
    }

    /**
     * 该用户全部任务（新→旧；E.5-E 质量统计用）。
     *
     * <p>本方法只返回<b>当前进程内存</b>中的记录（重启丢失、容量上限内）；
     * 接口层的质量统计会再与 {@link ExtractionHistoryService} 回放的
     * {@code ai_tasks} 历史合并，不把内存部分冒充成全量。
     */
    public synchronized List<FactExtractionTask> listAll(long userId) {
        LinkedHashMap<String, FactExtractionTask> tasks = byUser.get(userId);
        if (tasks == null) {
            return List.of();
        }
        List<FactExtractionTask> newestFirst = new ArrayList<>(tasks.values());
        java.util.Collections.reverse(newestFirst);
        return List.copyOf(newestFirst);
    }

    /** 标记成功（仅供服务编排层调用）。 */
    public synchronized void markSucceeded(FactExtractionTask task, FactExtractionTask.Summary summary) {
        task.markSucceeded(summary, clock.instant());
    }

    /** 标记失败（仅供服务编排层调用；重试运行失败会计入 retryCount）。 */
    public synchronized void markFailed(FactExtractionTask task, String reason) {
        task.markFailed(reason, clock.instant());
    }

    /** 开始重试（仅供服务编排层调用）。 */
    public synchronized void beginRetry(FactExtractionTask task) {
        task.beginRetry();
    }

    /** 测试支持：清空全部任务。 */
    public synchronized void clear() {
        byUser.clear();
    }

    private static void trimHistory(LinkedHashMap<String, FactExtractionTask> tasks) {
        while (tasks.size() > MAX_HISTORY_PER_USER) {
            String oldest = tasks.keySet().iterator().next();
            tasks.remove(oldest);
        }
    }
}
