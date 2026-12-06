package com.jobpilot.job.domain;

import java.time.Instant;
import java.util.Objects;

/**
 * 岗位字段级来源记录（E.3-B，对应 {@code job_field_provenance} / ddl-spec §3.10）。
 *
 * <p>字段：{@code id, user_id, job_id, field_name, field_value_text, source_type,
 * source_ref, version_no, changed_at, is_current}。
 *
 * <p><b>changed_by 未纳入</b>：ddl-spec §3.10 标注其类型【待决】Q-14
 * （BIGINT 用户 id 还是 VARCHAR 系统标识无依据）——按"不得自行改 DDL"的约束，
 * 本阶段不写该列，迁移 V8 也暂不含它（详见 E.3-B 未实现边界报告）。
 *
 * <p><b>唯一性语义</b>（DB §2.7c L349）：同一 (job_id, field_name) 只能有一行
 * {@code is_current=1}；历史行 {@code is_current=0}。由生成列 + 唯一索引保证
 * （迁移 V8），服务层在同一事务内"先置旧 0、再插新 1"。
 *
 * @param id              主键
 * @param userId          归属用户（隔离键，与 job 一致）
 * @param jobId           所属职位
 * @param fieldName       字段名（如 title/company/location/jd_text/lifecycle_status）
 * @param fieldValueText  该字段的值（TEXT；JD 全文也在此，便于追溯）
 * @param sourceType      来源类型（本阶段仅 user_edit）
 * @param sourceRef       来源引用（MVP：source_url 或 source_platform）
 * @param versionNo       该字段的版本号（从 1 递增）
 * @param changedAt       变更时间（UTC）
 * @param current         是否为当前值
 */
public record JobFieldProvenance(
        long id,
        long userId,
        long jobId,
        String fieldName,
        String fieldValueText,
        ProvenanceSourceType sourceType,
        String sourceRef,
        int versionNo,
        Instant changedAt,
        boolean current) {

    public static final int FIELD_NAME_MAX = 128;

    public JobFieldProvenance {
        if (id <= 0) {
            throw new IllegalArgumentException("provenance id 必须为正整数");
        }
        if (userId <= 0) {
            throw new IllegalArgumentException("userId 必须为正整数");
        }
        if (jobId <= 0) {
            throw new IllegalArgumentException("jobId 必须为正整数");
        }
        if (fieldName == null || fieldName.isBlank() || fieldName.length() > FIELD_NAME_MAX) {
            throw new IllegalArgumentException("field_name 必须非空白且不超过 " + FIELD_NAME_MAX);
        }
        Objects.requireNonNull(fieldValueText, "field_value_text 不能为 null");
        Objects.requireNonNull(sourceType, "source_type 不能为 null");
        if (versionNo <= 0) {
            throw new IllegalArgumentException("version_no 必须从 1 开始");
        }
        Objects.requireNonNull(changedAt, "changed_at 不能为 null");
    }
}
