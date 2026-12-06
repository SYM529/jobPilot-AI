package com.jobpilot.review.repository;

import java.util.List;
import java.util.Optional;

import com.jobpilot.review.domain.ClaimReviewRecord;
import com.jobpilot.review.domain.ClaimReviewStatus;
import com.jobpilot.review.domain.ClaimReviewTask;

/**
 * 人工复核仓储端口（E.20-F）。
 *
 * <h2>契约</h2>
 * <ul>
 *   <li><b>租户隔离是方法参数的一部分</b>：每个方法都带 {@code userId}，
 *       不存在"只按 taskId 读写"的入口，跨用户访问在接口层不可表达；</li>
 *   <li><b>待复核任务唯一</b>：{@code (userId, applicationVersionId, claimFamilyId)}
 *       同时最多一条 {@code pending}；插入时若已存在，抛 409 12
 *       （未来落库由唯一索引兜底，见迁移提案）；</li>
 *   <li><b>历史只追加</b>：唯一的写历史入口是 {@link #submit}（与任务更新同原子边界），
 *       没有"改结论/删记录"的入口，也没有脱离任务更新的孤立追加方法
 *       （原 appendRecord 因全仓零调用且绕过原子边界，于 E.20-F-S 删除）；</li>
 *   <li><b>并发提交</b>：{@link #updateIfRevision} 是乐观锁——只有 revision 与期望值一致
 *       才替换，否则返回 {@code false}，由服务层重读后重试，避免并发下丢记录；</li>
 *   <li>本地验证排序：列表按 {@code id} 倒序（新的在前），历史按 {@code id} 正序（先后可读）。</li>
 * </ul>
 *
 * <h2>实现状态（如实声明）</h2>
 * <p>当前只有 {@link InMemoryClaimReviewRepository}（进程内存，重启丢失）。
 * JDBC 实现<b>依赖尚不存在的新表</b>，属 V19 提案范围，获批前不实现、不装配——
 * 这样 {@code persistence=jdbc} 下会因缺少 Bean 直接启动失败，
 * 而不是悄悄退化成内存实现冒充持久化。
 */
public interface ClaimReviewRepository {

    /**
     * 插入一条待复核任务。
     *
     * @throws com.jobpilot.common.exception.BusinessException
     *         已存在同一目标的待复核任务时 409 12
     */
    ClaimReviewTask insert(ClaimReviewTask task);

    /** 按主键 + 用户读取；不存在或不属于该用户 → empty（调用方统一 404 12）。 */
    Optional<ClaimReviewTask> findByIdAndUserId(long taskId, long userId);

    /** 查同一目标当前的待复核任务（用于判重与幂等提示）。 */
    Optional<ClaimReviewTask> findOpen(
            long userId, long applicationVersionId, String claimFamilyId);

    /** 分页列出该用户的复核任务；{@code status} 为 null 表示全部。 */
    List<ClaimReviewTask> findByUserId(
            long userId, ClaimReviewStatus status, int page, int pageSize);

    /** 同条件下的总数（分页用）。 */
    long countByUserId(long userId, ClaimReviewStatus status);

    /**
     * 乐观锁更新任务快照。
     *
     * @param expectedRevision 期望的旧 revision
     * @return 更新成功 true；revision 已被其他请求推进返回 false
     */
    boolean updateIfRevision(ClaimReviewTask task, int expectedRevision);

    /**
     * 原子提交：revision 匹配时<b>同时</b>更新任务快照并追加一条记录。
     *
     * <p>为什么需要这个组合操作：分成"先更新再追加"两步时，任一步失败都会留下
     * "状态变了但没有历史"或"有历史但状态没变"的半成品。未来 JDBC 实现把这两步
     * 放进同一事务即可（迁移提案 §7）。
     *
     * <p>E.20-F-S 起记录携带 revision（= 提交后任务 revision）：
     * 实现必须校验 {@code record.revision() == expectedRevision + 1}，
     * 不匹配属编程错误，立即拒绝——保证历史 revision 与任务严格一一对应。
     *
     * @return 追加成功的记录；revision 不匹配（被并发推进）返回 empty，由服务层重试
     */
    Optional<ClaimReviewRecord> submit(
            ClaimReviewTask updated, int expectedRevision, ClaimReviewRecord record);

    /** 某任务的全部复核记录（按提交顺序，旧→新）。 */
    List<ClaimReviewRecord> findRecords(long userId, long taskId);

    /** 当前用户的复核任务数量（按状态，供影响面概览）。 */
    long countByUserIdAndClaimFamily(long userId, String claimFamilyId, ClaimReviewStatus status);

    /** 清空（仅测试替身使用；JDBC 实现不提供该方法）。 */
    void clear();
}
