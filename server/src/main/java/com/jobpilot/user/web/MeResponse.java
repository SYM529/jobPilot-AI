package com.jobpilot.user.web;

import java.time.Instant;

import com.jobpilot.user.domain.User;
import com.jobpilot.user.domain.UserStatus;

/**
 * 当前用户身份响应（E.2-C2-c，端点契约 A-6 成功体）。
 *
 * <p>形状固定为 {@code { email, displayName, status, createdAt }}——
 * <b>刻意不含 {@code id}</b>（契约 §6：自增主键不下发，与 A-1 同一判断）。
 * {@code status} 可能为 {@code disabled}（令牌签发后账号被停用的 ≤2h 窗口内），
 * 客户端应据此引导重新登录（重登会得到 42202）。
 */
public record MeResponse(
        String email,
        String displayName,
        String status,
        Instant createdAt) {

    public static MeResponse from(User user) {
        return new MeResponse(
                user.email(),
                user.displayName(),
                user.status().dbValue(),
                user.createdAt());
    }
}
