package com.jobpilot.job.repository;

import java.util.List;
import java.util.Optional;

import com.jobpilot.job.domain.JobFieldProvenance;
import com.jobpilot.job.domain.ProvenanceSourceType;

/**
 * 岗位字段来源仓储（E.3-B，对应 {@code job_field_provenance} / ddl-spec §3.10）。
 *
 * <p><b>不可变历史 + 单条 current</b>：写入只有两种动作——
 * {@link #deactivateCurrent}（旧 current 置 0）与 {@link #insert}（新行 is_current=1）。
 * 二者必须在<b>同一事务</b>内执行（DB §2.7c L350），由服务层保证。
 * 数据库侧由生成列唯一索引 {@code uk_current} 兜底（并发冲突 → DuplicateKeyException）。
 *
 * <p><b>隔离</b>：所有方法带 {@code userId}；job 归属由上层先校验。
 */
public interface JobProvenanceRepository {

    /** 插入一行（current 由参数决定；本阶段写入的行均为 current=true）。 */
    JobFieldProvenance insert(
            long userId,
            long jobId,
            String fieldName,
            String fieldValueText,
            ProvenanceSourceType sourceType,
            String sourceRef,
            int versionNo,
            boolean current);

    /** 把该字段当前的 current 行置为历史（is_current=0）。 */
    void deactivateCurrent(long userId, long jobId, String fieldName);

    /** 当前字段来源（is_current=1，按 field_name 升序）。 */
    List<JobFieldProvenance> findCurrentByJob(long userId, long jobId);

    /** 某字段下一个版本号（当前最大 + 1；无记录为 1）。 */
    int nextVersionNo(long userId, long jobId, String fieldName);

    /** 某一字段的当前记录（用于判断是否需要新增版本）。 */
    Optional<JobFieldProvenance> findCurrentByJobAndField(long userId, long jobId, String fieldName);
}
