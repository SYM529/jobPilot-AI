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
        String refreshToken) {

    @Override
    public String toString() {
        // access token 是短期凭据、refresh token 是长期凭据，两者都不进日志
        return "LoginResult{userId=" + userId
                + ", accessToken=<withheld>"
                + ", accessTokenExpiresIn=" + accessTokenExpiresIn
                + ", refreshToken=<withheld>}";
    }
}
