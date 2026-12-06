package com.jobpilot.job.repository;

import java.time.Instant;
import java.util.List;
import java.util.Optional;

import com.jobpilot.job.domain.Job;
import com.jobpilot.job.domain.JobLifecycleStatus;

/**
 * 职位仓储（E.3-B，对应 {@code jobs} 表 / ddl-spec §3.9）。
 *
 * <p><b>隔离约束（强制）</b>：每个方法都必须带 {@code userId}；
 * 不存在"按 id 全局查询"的方法。查不到（不存在/属于他人/已软删除）
 * 一律 {@link Optional#empty()}，上层映射为 404 40405，不泄露存在性。
 */
public interface JobRepository {

    /** 新建职位（{@code first_seen/last_seen/created_at} 由数据库时钟写入）。 */
    Job insert(NewJob newJob);

    /** 按 id + userId 查询（软删除不可见）。 */
    Optional<Job> findByIdAndUserId(long id, long userId);

    /** 分页查询当前用户职位。 */
    Page findByUserId(long userId, Query query);

    /** 按 dedupe_key 查询（去重前置检查；唯一键仍是最终保障）。 */
    Optional<Job> findByUserIdAndDedupeKey(long userId, String dedupeKey);

    /** 整体更新可编辑字段（不含 dedupe/company_normalized/jd_hash 之外的计算列，它们由 service 传入）。 */
    void updateContent(long userId, long jobId, ContentUpdate update);

    /** 只更新生命周期状态。 */
    void updateStatus(long userId, long jobId, JobLifecycleStatus status);

    /**
     * 新建内容。
     *
     * @param sourcePlatform   来源平台（手动导入默认 manual）
     * @param sourceJobId      平台职位 id（可空）
     * @param dedupeKey        去重键
     * @param title            职位名
     * @param company          公司名
     * @param companyNormalized 归一化公司名
     * @param location         地点（可空）
     * @param salaryText       薪资文本（可空）
     * @param jdText           原始 JD（可空）
     * @param jdTextHash       JD 摘要（可空）
     * @param lifecycleStatus  初始状态
     * @param sourceUrl        来源链接（可空）
     */
    record NewJob(
            long userId,
            String sourcePlatform,
            String sourceJobId,
            String dedupeKey,
            String title,
            String company,
            String companyNormalized,
            String location,
            String salaryText,
            String jdText,
            String jdTextHash,
            JobLifecycleStatus lifecycleStatus,
            String sourceUrl) {
    }

    /** 更新内容（dedupe/jd 摘要由 service 重新计算后传入）。 */
    record ContentUpdate(
            String title,
            String company,
            String companyNormalized,
            String dedupeKey,
            String location,
            String salaryText,
            String jdText,
            String jdTextHash,
            String sourcePlatform,
            String sourceUrl) {
    }

    /**
     * 分页查询条件（排序字段白名单由 service 校验后传入列名）。
     *
     * @param keyword 关键词（E.11 / E11-2）：对 {@code title} 与 {@code company} 做
     *                <b>包含匹配</b>；{@code null} 表示不过滤。已由 service 去空白、
     *                限长并转小写比较；实现负责转义 {@code %} / {@code _} / {@code \}
     *                （不得把用户输入当通配符）。匹配在数据库侧完成，<b>不是</b>
     *                "先全量取出再前端过滤"。
     */
    record Query(
            JobLifecycleStatus statusFilter,
            int page,
            int pageSize,
            String sortColumn,
            boolean ascending,
            String keyword) {
    }

    /** 分页结果。 */
    record Page(List<Job> items, long total) {
    }
}
