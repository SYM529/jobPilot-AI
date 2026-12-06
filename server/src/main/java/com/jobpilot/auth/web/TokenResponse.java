package com.jobpilot.auth.web;

import com.fasterxml.jackson.annotation.JsonInclude;

/**
 * 令牌响应载荷（E.2-C2-c，端点契约 A-2/A-3 成功体）。
 *
 * <p>基础形状为 {@code { accessToken, tokenType, expiresIn }}；
 * refresh token <b>永不出现在响应体</b>——它只通过 HttpOnly cookie 下发
 * （{@link RefreshCookieWriter}）。
 *
 * <p>E.22-A-R3e：登录响应加性字段 {@code rotationKey}（43 字符 base64url）。
 * 未配置 rotation 密钥时字段省略；轮换响应不带该字段。
 */
@JsonInclude(JsonInclude.Include.NON_NULL)
public record TokenResponse(
        String accessToken,
        String tokenType,
        long expiresIn,
        String rotationKey) {

    /** 契约固定 {@code tokenType = "Bearer"}。 */
    public static TokenResponse bearer(String accessToken, long expiresIn) {
        return new TokenResponse(accessToken, "Bearer", expiresIn, null);
    }

    /** 登录成功：携带加性 {@code rotationKey}（可为 {@code null}，序列化时省略）。 */
    public static TokenResponse bearer(String accessToken, long expiresIn, String rotationKey) {
        return new TokenResponse(accessToken, "Bearer", expiresIn, rotationKey);
    }
}
