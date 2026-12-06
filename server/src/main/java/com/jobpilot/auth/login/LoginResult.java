package com.jobpilot.auth.login;

/**
 * 登录结果（E.2-C2-b）。
 *
 * <p><b>安全边界</b>：{@code refreshToken} 是明文令牌，只允许在内存中流向 HTTP 层
 * （写 HttpOnly cookie）；自定义 {@code toString()} 不输出任何令牌材料。
 */
public record LoginResult(
        long userId,
        String accessToken,
        long accessTokenExpiresIn,
        String refreshToken,
        String rotationKey) {

    @Override
    public String toString() {
        // access token / refresh token / rotationKey 都不进日志
        return "LoginResult{userId=" + userId
                + ", accessToken=<withheld>"
                + ", accessTokenExpiresIn=" + accessTokenExpiresIn
                + ", refreshToken=<withheld>"
                + ", rotationKey=" + (rotationKey == null ? "null" : "<withheld>") + "}";
    }
}
