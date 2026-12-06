package com.jobpilot.match.repository;

import java.math.BigDecimal;
import java.util.List;
import java.util.Optional;

import com.jobpilot.match.domain.JobMatch;
import com.jobpilot.match.domain.MatchVerdict;

/**
 * 匹配结果仓储（E.4-A，对应 {@code job_matches} 表 / ddl-spec §3.11）。
 *
 * <p><b>隔离</b>：所有方法带 {@code userId}；没有"按 id 全局查询"的通道，
 * 越权在接口层面不可达（与 job/resume 仓储同一约定）。
 *
 * <p><b>不可变</b>：没有 update/delete——匹配结果是历史记录，
 * 唯一键 {@code (user_id, job_id, resume_version_id, model_version, weight_config_version)}
 * 保证"同算法同权重的同一组合只有一条"。
 */
public interface JobMatchRepository {

    /** 写入结果（{@code created_at} 由数据库时钟生成）。 */
    JobMatch insert(NewMatch match);

    /** 按 id + userId 查询。 */
    Optional<JobMatch> findByIdAndUserId(long id, long userId);

    /** 按唯一键查询（重复提交的前置检查；唯一约束仍是最终保障）。 */
    Optional<JobMatch> findByKey(
            long userId, long jobId, long resumeVersionId, String modelVersion, String weightConfigVersion);

    /** 分页查询当前用户结果（可按职位过滤）。 */
    Page findByUserId(long userId, Query query);

    /**
     * 新建内容。
     *
     * @param resumeId   简历（E.4-B FK-1：与 resumeVersionId 组成"版本属于该简历"的复合外键）
     * @param scoreTotal 分数；{@code null} 表示"无可评估要求，无法计算"（Q-15 已批准列可空）。
     *                   类型为 {@link BigDecimal}，与列 {@code DECIMAL(6,3)} 对齐（E.4-C1）。
     * @param dimScores  维度 JSON
     * @param reasons    解释包 JSON
     * @param gaps       缺口 JSON
     * @param hardGates  未满足的必需条件 JSON
     */
    record NewMatch(
            long userId,
            long jobId,
            long resumeId,
            long resumeVersionId,
            BigDecimal scoreTotal,
            MatchVerdict verdict,
            String dimScores,
            String reasons,
            String gaps,
            String hardGates,
            String modelVersion,
            String weightConfigVersion) {
    }

    /** 查询条件。 */
    record Query(Long jobId, int page, int pageSize) {
    }

    /** 分页结果。 */
    record Page(List<JobMatch> items, long total) {
    }
}
