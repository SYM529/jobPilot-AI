package com.jobpilot.auth.web;

/**
 * 令牌响应载荷（E.2-C2-c，端点契约 A-2/A-3 成功体）。
 *
 * <p>形状固定为 {@code { accessToken, tokenType, expiresIn }}；
 * refresh token <b>永不出现在响应体</b>——它只通过 HttpOnly cookie 下发
 * （{@link RefreshCookieWriter}）。
 */
public record TokenResponse(
        String accessToken,
        String tokenType,
        long expiresIn) {

    /** 契约固定 {@code tokenType = "Bearer"}。 */
    public static TokenResponse bearer(String accessToken, long expiresIn) {
        return new TokenResponse(accessToken, "Bearer", expiresIn);
    }
}
