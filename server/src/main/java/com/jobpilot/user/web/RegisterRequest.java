package com.jobpilot.user.web;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

/**
 * 注册请求体（E.2-C4，端点契约 A-1）。
 *
 * <p>校验严格对齐契约 §1：
 * <ul>
 *   <li>{@code email}：必填、≤254（RFC 5321 上限，领域常量同源）。<b>格式校验在服务层、
 *       于 {@code Emails.normalize} 之后进行</b>（E.2-C4 修正：DTO 的 {@code @Email} 会在
 *       规范化之前拒绝带首尾空白的合法邮箱，违背 Q-04 的 trim 语义，故后置）；</li>
 *   <li>{@code password}：必填、12~128 字符（{@code PasswordHasher} 默认策略）；
 *       <b>不回显、不进任何响应</b>；</li>
 *   <li>{@code displayName}：必填（非空白）、≤64。</li>
 * </ul>
 * 校验失败 ⇒ 400 {@code 40001} + {@code data.errors[]}（统一包络唯一例外）。
 */
public record RegisterRequest(
        @NotBlank(message = "email 不能为空")
        @Size(max = 254, message = "email 长度不得超过 254")
        String email,

        @NotBlank(message = "password 不能为空")
        @Size(min = 12, max = 128, message = "password 长度必须在 12~128 字符之间")
        String password,

        @NotBlank(message = "displayName 不能为空")
        @Size(max = 64, message = "displayName 长度不得超过 64")
        String displayName) {
}
