package com.jobpilot.claim.repository;

import java.math.BigDecimal;
import java.util.Collection;
import java.util.List;
import java.util.Optional;

import com.jobpilot.claim.domain.Claim;
import com.jobpilot.claim.domain.ClaimSourceType;
import com.jobpilot.claim.domain.ClaimType;
import com.jobpilot.claim.domain.ClaimVerificationStatus;

/**
 * 事实仓储（对应 {@code claims} 表 / ddl-spec §3.6）。
 *
 * <p><b>没有 updateText / delete</b>：文本"修改"= 新增一行（新 claimId、versionNo+1、
 * supersedesId 指向旧行），这是设计的硬约束；软删除由 {@link #softDelete} 表达。
 *
 * <p><b>状态流转只能用条件更新</b>（{@link #compareAndSetStatus}）：
 * {@code WHERE verification_status = :expected}，返回受影响行数。
 * 这样"两个请求同时确认"只有一个成功，另一个得到 0 行——而不是两边都"成功"。
 *
 * <p><b>隔离</b>：所有方法带 {@code userId}，没有"按 id 全局查询"的通道。
 */
public interface ClaimRepository {

    /** 写入一条 Claim 版本（{@code created_at}/{@code updated_at} 由数据库时钟生成）。 */
    Claim insert(NewClaim claim);

    /** 按主键 + 用户查询。 */
    Optional<Claim> findByIdAndUserId(long id, long userId);

    /** 按业务 ID（版本级）+ 用户查询。 */
    Optional<Claim> findByClaimIdAndUserId(String claimId, long userId);

    /** 批量按业务 ID 查询（匹配时一次取多族事实）。 */
    List<Claim> findByClaimIds(long userId, Collection<String> claimIds);

    /** 某逻辑事实的全部版本（version_no 升序）。 */
    List<Claim> findByFamily(long userId, String claimFamilyId);

    /** 分页查询当前用户的事实（可按状态过滤；默认按 id 倒序）。 */
    Page findByUserId(long userId, Query query);

    /** 当前用户某 family 的下一个版本号（无版本时为 1）。 */
    int nextVersionNo(long userId, String claimFamilyId);

    /** 同用户同类型同文本是否已存在（去重；数据库唯一键仍是最终保障）。 */
    boolean existsByTypeAndTextHash(long userId, ClaimType type, String claimTextHash);

    /**
     * 条件状态更新（CAS）。
     *
     * @return 受影响行数（1 = 本次流转生效；0 = 状态已被别人改过或行不存在）
     */
    int compareAndSetStatus(
            long userId, String claimId,
            ClaimVerificationStatus expected, ClaimVerificationStatus target);

    /**
     * 条件状态更新 + <b>版本新鲜度守卫</b>（E.5-E1：并发竞态窗口封闭）。
     *
     * <p>在 {@link #compareAndSetStatus} 的全部条件之上，额外要求该行仍是
     * family 内的最新版本——把"检查是否最新"与"写入状态"合并为一次原子操作，
     * 封闭"检查后、写入前出现新版本"的竞态窗口（检查-写入分离的普通先查后改
     * 不具备原子性，不得以此宣称并发安全）。
     *
     * @return 受影响行数（0 = 状态已变 / 行不存在 / <b>已有更新版本</b>）
     */
    int compareAndSetStatusIfLatestVersion(
            long userId, String claimId,
            ClaimVerificationStatus expected, ClaimVerificationStatus target);

    /** 软删除（置 {@code deleted_at}）。返回受影响行数。 */
    int softDelete(long userId, String claimId);

    /**
     * 新建内容。
     *
     * @param confidence 仅 AI 提取时有值；用户提供必须为 null（设计明确）
     */
    record NewClaim(
            long userId,
            String claimFamilyId,
            String claimId,
            int versionNo,
            ClaimType claimType,
            String claimText,
            String claimTextHash,
            ClaimSourceType sourceType,
            ClaimVerificationStatus verificationStatus,
            BigDecimal confidence,
            Long supersedesId) {
    }

    /** 查询条件。 */
    record Query(ClaimVerificationStatus status, int page, int pageSize) {
    }

    /** 分页结果。 */
    record Page(List<Claim> items, long total) {
    }
}
