package com.jobpilot.job.web;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

/**
 * 整体更新职位请求（E.3-B，PUT /api/v1/jobs/{jobId}）。
 *
 * <p>PUT 整体替换语义：所有可编辑字段随请求提交；{@code lifecycleStatus} 为 null 时
 * 保持原状态（状态也可用独立端点更新）。{@code lifecycleStatus} 用字符串接收，
 * 由服务层严格校验（active/closed/unknown），非法值 → 400 40001。
 */
public record UpdateJobRequest(
        @NotBlank(message = "title 不能为空")
        @Size(max = 255, message = "title 长度不得超过 255")
        String title,

        @NotBlank(message = "company 不能为空")
        @Size(max = 255, message = "company 长度不得超过 255")
        String company,

        @Size(max = 255, message = "location 长度不得超过 255")
        String location,

        @Size(max = 255, message = "salaryText 长度不得超过 255")
        String salaryText,

        @NotBlank(message = "jdText 不能为空")
        @Size(max = 200_000, message = "jdText 不得超过 200000 字符")
        String jdText,

        @Size(max = 32, message = "sourcePlatform 长度不得超过 32")
        String sourcePlatform,

        @Size(max = 1024, message = "sourceUrl 长度不得超过 1024")
        String sourceUrl,

        String lifecycleStatus) {
}
