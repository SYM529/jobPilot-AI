package com.jobpilot.match.web;

import jakarta.validation.constraints.Positive;

/**
 * 新建匹配请求（E.4-A）。
 *
 * <p><b>没有 userId 字段</b>——身份只来自认证上下文。未知字段会被拒绝
 * （{@code FAIL_ON_UNKNOWN_PROPERTIES}），因此"塞一个 userId 进来"是 400 而不是被静默忽略。
 *
 * @param resumeId        简历（用于校验版本归属）
 * @param resumeVersionId 简历版本（匹配的实际依据）
 * @param jobId           职位
 */
public record CreateMatchRequest(
        @Positive(message = "resumeId 必须为正整数") long resumeId,
        @Positive(message = "resumeVersionId 必须为正整数") long resumeVersionId,
        @Positive(message = "jobId 必须为正整数") long jobId) {
}
