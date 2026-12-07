package com.jobpilot.aitask.repository;

import java.time.Instant;
import java.util.List;
import java.util.Optional;

import com.jobpilot.aitask.domain.AiTask;
import com.jobpilot.aitask.domain.AiTaskType;

/**
 * 异步任务仓储端口（{@code ai_tasks} / V21）。
 *
 * <h2>并发语义</h2>
 * <ul>
 *   <li>{@link #enqueue} 对 {@code (userId, idempotencyKey)} 幂等：重复提交返回同一任务，
 *       不产生第二次副作用；</li>
 *   <li>{@link #claimNext} 原子领取：只有 {@code queued} 且退避时间已到才可领取，
 *       领取时 {@code lease_generation + 1}；</li>
 *   <li>{@link #markCompleted} / {@link #markFailedOrRetried} 都必须同时匹配
 *       {@code running + locked_by + lease_generation}（fencing）：租约已易主的旧 worker
 *       写入返回 false，不得覆盖新 worker 的状态；</li>
 *   <li>{@link #reclaimExpired} 处理租约过期的 {@code running}：按重试上限转入
 *       {@code queued} 或 {@code failed}，与显式失败共用同一 0..3 预算；</li>
 *   <li>{@link #releaseByWorker} 只用于正常停机：回到 queued，<b>不消耗</b>重试次数。</li>
 * </ul>
 *
 * <p>所有查询/更新都带 {@code userId} 或由 worker 所有权条件限定，不提供
 * “只按 taskId 任意读写”的入口。
 */
public interface AiTaskRepository {

    /** 入队（幂等）。 */
    AiTask enqueue(long userId, AiTaskType taskType, String idempotencyKey, String payloadJson);

    /** 按用户查任务（跨用户不可达）。 */
    Optional<AiTask> findByIdAndUserId(long id, long userId);

    /** 某用户最近的异步任务（新→旧）。 */
    List<AiTask> listByUserId(long userId, int limit);

    /**
     * 某用户某任务类型的最近任务（新→旧；抽取历史/统计用）。
     *
     * <p>与 {@link #listByUserId} 分开：新增任务类型后，通用列表不会把
     * 某一类型的历史挤出窗口。实现侧上限为 {@link #MAX_TYPE_LIST_LIMIT}。
     */
    List<AiTask> listByUserIdAndType(long userId, AiTaskType taskType, int limit);

    /** 按类型读取时的单次最大条数（历史/统计的读取上限）。 */
    int MAX_TYPE_LIST_LIMIT = 1000;

    /**
     * 领取下一条可执行任务。
     *
     * @param workerId     本 worker 唯一标识（实例 + 进程启动 UUID）
     * @param now          当前时间（由调用方 Clock 提供，便于测试）
     * @param leaseSeconds 租约时长（秒）
     */
    Optional<AiTask> claimNext(String workerId, Instant now, int leaseSeconds);

    /** 成功终态；返回是否写入成功（所有权/租约不匹配时 false）。 */
    boolean markCompleted(
            long id, String workerId, long leaseGeneration, String resultJson, Instant now);

    /**
     * 显式失败：{@code retryCount < maxRetries} → 退避后重新排队；
     * 否则 → {@code failed}。返回是否写入成功。
     *
     * @param task 已领取的任务快照（读取 id / leaseGeneration / retryCount）
     */
    boolean markFailedOrRetried(
            AiTask task, String workerId, String errorCode, int maxRetries, Instant now);

    /** 回收租约过期的 running 任务（按重试上限转入 queued 或 failed）；返回处理条数。 */
    int reclaimExpired(Instant now, int maxRetries);

    /** 正常停机释放本 worker 持有的 running 任务（回到 queued，不消耗重试预算）。 */
    int releaseByWorker(String workerId);

    /** 第 {@code retryCount} 次失败后的退避秒数：1 → 1s，2 → 2s，3 → 4s。 */
    static int backoffSeconds(int retryCount) {
        if (retryCount <= 0) {
            return 1;
        }
        return 1 << (Math.min(retryCount, MAX_BACKOFF_POWER) - 1);
    }

    int MAX_BACKOFF_POWER = 3;
}
