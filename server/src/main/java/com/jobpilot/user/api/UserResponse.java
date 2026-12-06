package com.jobpilot.user.api;

import com.jobpilot.user.domain.User;

/**
 * 用户响应（E.2-B3）。
 *
 * <p><b>刻意不包含</b>：主键 {@code id}（内部标识，可被用于枚举）、
 * {@code status}（取值域在设计中未定义，见 Q-03）、任何密码材料（{@link User} 本身也不含）。
 *
 * <p>时间统一为 UTC ISO-8601 字符串（以 {@code Z} 结尾），
 * 与 E.2-A 的 {@code ApiResponse.timestamp} 保持同一表示方式，不依赖序列化器配置。
 *
 * @param email       登录邮箱
 * @param displayName 展示名
 * @param createdAt   创建时间（UTC ISO-8601）
 */
public record UserResponse(String email, String displayName, String createdAt) {

    /** 领域对象 → 响应。 */
    public static UserResponse from(User user) {
        return new UserResponse(
                user.email(),
                user.displayName(),
                user.createdAt().toString());
    }
}
