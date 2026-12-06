package com.jobpilot.resume.web;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

/**
 * 人工修改简历内容的请求体（E.3-A §A6）。
 *
 * <p><b>只含文本</b>：不接受 userId / resumeId / versionId / source——
 * 归属与来源由服务端决定（userId 来自令牌，source 固定 user_edit）。
 * 未知字段全局拒绝（{@code FAIL_ON_UNKNOWN_PROPERTIES}）。
 *
 * @param content 修改后的纯文本；不得空白；上限与 {@code app.resume.max-edited-text-chars} 一致
 */
public record UpdateResumeContentRequest(
        @NotBlank(message = "content 不能为空")
        @Size(max = 200_000, message = "content 不得超过 200000 字符")
        String content) {
}
