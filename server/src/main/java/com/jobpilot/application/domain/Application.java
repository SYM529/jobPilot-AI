package com.jobpilot.application.domain;

import java.time.Instant;
import java.util.Objects;

/**
 * 申请记录（一条投递，对应 {@code applications} 表 / ddl-spec §3.12）。
 *
 * <p><b>字段严格按冻结设计</b>：{@code user_id, job_id, resume_version_id(NULL),
 * status(7 值), applied_at(NULL), source(2 值), completion_source(NULL),
 * completion_note, failure_reason(≤512), notes, created_at, updated_at, deleted_at}。
 * <b>没有 content_hash</b>（D.2 已删除，真相源在 application_versions——禁止再建）；
 * <b>没有 resume_id / job_match_id 列</b>——匹配一致性只在创建时校验，不落列。
 *
 * <p><b>业务不变量</b>：同一用户同一岗位仅一条申请（UQ(user_id, job_id)，DB L386）。
 */
public record Application(
        long id,
        long userId,
        long jobId,
        Long resumeVersionId,
        ApplicationStatus status,
        Instant appliedAt,
        ApplicationEnums.Source source,
        ApplicationEnums.CompletionSource completionSource,
        String completionNote,
        String failureReason,
        String notes,
        Instant createdAt,
        Instant updatedAt,
        Instant deletedAt) {

    /** failure_reason 列长（VARCHAR(512)）。 */
    public static final int MAX_FAILURE_REASON_LENGTH = 512;

    public Application {
        if (id <= 0) {
            throw new IllegalArgumentException("id 必须为正整数");
        }
        if (userId <= 0) {
            throw new IllegalArgumentException("userId 必须为正整数");
        }
        if (jobId <= 0) {
            throw new IllegalArgumentException("jobId 必须为正整数");
        }
        if (resumeVersionId != null && resumeVersionId <= 0) {
            throw new IllegalArgumentException("resumeVersionId 必须为正整数或 null");
        }
        Objects.requireNonNull(status, "status 不能为 null");
        Objects.requireNonNull(source, "source 不能为 null");
        if (failureReason != null && failureReason.length() > MAX_FAILURE_REASON_LENGTH) {
            throw new IllegalArgumentException(
                    "failureReason 不得超过 " + MAX_FAILURE_REASON_LENGTH + " 字符");
        }
        Objects.requireNonNull(createdAt, "createdAt 不能为 null");
        Objects.requireNonNull(updatedAt, "updatedAt 不能为 null");
    }

    public boolean isDeleted() {
        return deletedAt != null;
    }
}
