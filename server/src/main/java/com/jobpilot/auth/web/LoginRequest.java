package com.jobpilot.auth.web;

import jakarta.validation.constraints.NotBlank;

/**
 * 登录请求体（E.2-C2-c，端点契约 A-2）。
 *
 * <p>校验只做「非空白」：格式问题（不存在、大小写、软删除）一律交给服务层的
 * 防枚举路径统一返回 {@code 40102}——在参数层做 email 格式校验会制造
 * 「格式错误的邮箱」与「不存在的邮箱」两条可区分的响应，破坏防枚举一致性。
 * 密码同样只验非空白；长度策略只在 {@code PasswordHasher.hash}（注册/改密）生效，
 * 登录路径的错误密码直接走 Argon2 验证失败。
 */
public record LoginRequest(
        @NotBlank(message = "email 不能为空") String email,
        @NotBlank(message = "password 不能为空") String password) {
}
