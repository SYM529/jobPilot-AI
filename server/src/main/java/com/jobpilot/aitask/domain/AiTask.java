package com.jobpilot.aitask.domain;

import java.time.Instant;
import java.util.Objects;

/**
 * 异步任务（对应 {@code ai_tasks} 表 / V21；ddl-spec §3.16）。
 *
 * <p><b>不可变快照</b>：本 record 是某一时刻的任务行；状态流转由仓储以
 * <b>条件 UPDATE</b> 落库（同时校验 {@code status / locked_by / lease_generation /
 * lease_until}），不做读改写，避免多 worker 互相覆盖。
 *
 * <p><b>身份与隔离</b>：{@code userId} 是任务归属；worker 只从任务行取 userId，
 * 不信任 payload 中的身份字段。所有查询都以 userId 为条件。
 *
 * <p><b>重试</b>：{@code retryCount} 0..3，只由「可重试失败」与「租约过期回收」递增；
 * 达到上限后进入 {@link AiTaskStatus#FAILED}，不得再排队。
 */
public record AiTask(
        long id,
        long userId,
        AiTaskType taskType,
        AiTaskStatus status,
        String idempotencyKey,
        String payloadJson,
        String resultJson,
        int retryCount,
        String errorCode,
        Instant startedAt,
        Instant finishedAt,
        String lockedBy,
        Instant leaseUntil,
        long leaseGeneration,
        Instant nextRetryAt,
        Instant createdAt) {

    /** 最大失败重试次数（0..3；第 4 次失败不得再排队）。 */
    public static final int MAX_FAILED_RETRIES = 3;

    public AiTask {
        if (id <= 0 || userId <= 0) {
            throw new IllegalArgumentException("id / userId 必须为正整数");
        }
        Objects.requireNonNull(taskType, "taskType 不能为 null");
        Objects.requireNonNull(status, "status 不能为 null");
        if (idempotencyKey == null || idempotencyKey.isBlank()
                || idempotencyKey.length() > 128) {
            throw new IllegalArgumentException("idempotencyKey 必须为 1..128 个字符");
        }
        if (retryCount < 0 || retryCount > MAX_FAILED_RETRIES) {
            throw new IllegalArgumentException("retryCount 必须在 0..3 内");
        }
        if (leaseGeneration < 0) {
            throw new IllegalArgumentException("leaseGeneration 不能为负");
        }
        if (errorCode != null && errorCode.length() > 64) {
            throw new IllegalArgumentException("errorCode 长度不得超过 64");
        }
        Objects.requireNonNull(createdAt, "createdAt 不能为 null");
    }

    /** 是否可被领取（仅 queued；退避时间由仓储的 WHERE 条件判断）。 */
    public boolean claimable() {
        return status == AiTaskStatus.QUEUED;
    }
}
