package com.jobpilot.job.web;

import jakarta.validation.constraints.NotBlank;

/**
 * 职位状态更新请求（E.3-B，PUT /api/v1/jobs/{jobId}/status）。
 *
 * <p>只允许冻结设计的三个取值：active / closed / unknown；
 * 不引入复杂状态流转（第一版由用户手动维护）。
 */
public record UpdateJobStatusRequest(
        @NotBlank(message = "status 不能为空")
        String status) {
}
