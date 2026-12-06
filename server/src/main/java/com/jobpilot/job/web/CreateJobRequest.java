package com.jobpilot.job.web;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

/**
 * 新建职位请求（E.3-B，POST /api/v1/jobs）。
 *
 * <p>用户粘贴完整 JD 的手动录入。校验与 DDL/领域一致：
 * title ≤255、company ≤255、location ≤255、salaryText ≤255、sourcePlatform ≤32、
 * sourceUrl ≤1024、jdText ≤200000（应用层上限）；title/company/jdText 必填。
 *
 * <p><b>不含</b> userId、source_job_id、dedupe_key、lifecycle_status 等系统字段——
 * 归属来自令牌，去重键由服务端计算，初始状态固定 active。
 */
public record CreateJobRequest(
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
        String sourceUrl) {
}
