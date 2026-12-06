package com.jobpilot.auth.web;

import java.util.Objects;

import org.springframework.http.HttpHeaders;

import com.jobpilot.auth.session.RefreshTokens;

import jakarta.servlet.http.HttpServletRequest;

/**
 * refresh token 的 cookie 读写（E.2-C2-c，端点契约 §0.1）。
 *
 * <p><b>契约固定的属性</b>：{@code HttpOnly; Secure; SameSite=Strict; Path=/api/v1/auth}。
 * 逐条理由见契约（HttpOnly 防 XSS 读取、Secure 仅 HTTPS、SameSite=Strict 挡跨站携带、
 * Path 收窄到认证端点）。{@code Max-Age=2592000}（30 天）来自契约 A-2。
 *
 * <p><b>明文令牌只在两个瞬间存在</b>：服务端生成后写入此 cookie、客户端提交后被
 * {@code SessionService} 立即摘要——不落任何存储与日志。
 */
public final class RefreshCookieWriter {

    /** 契约 §2/A-4 固定的 cookie 名。 */
    public static final String COOKIE_NAME = "jp_refresh";

    /** 只有认证端点能看到 refresh cookie。 */
    public static final String COOKIE_PATH = "/api/v1/auth";

    /** 契约 A-2：30 天（与 refresh 的滑动有效期一致）。 */
    public static final long MAX_AGE_SECONDS = 2_592_000L;

    /** 契约 §0.1 双保险之二：轮换端点必须携带的自定义头。 */
    public static final String CSRF_HEADER = "X-Requested-With";

    /** 契约 §3 固定的头值。 */
    public static final String CSRF_HEADER_VALUE = "XMLHttpRequest";

    private RefreshCookieWriter() {
    }

    /**
     * 登录 / 轮换成功后的 {@code Set-Cookie} 值。
     *
     * @param secure {@code Secure} 属性；由 {@code app.auth.cookie.secure} 配置决定
     *        （默认 {@code true} = fail-closed；本地 http 开发可显式关闭）。
     *        其余属性（HttpOnly / SameSite=Strict / Path / Max-Age）为契约固定值，不可配置。
     */
    public static String issuedCookie(String refreshToken, boolean secure) {
        Objects.requireNonNull(refreshToken, "refreshToken 不能为 null");
        return org.springframework.http.ResponseCookie
                .from(COOKIE_NAME, refreshToken)
                .httpOnly(true)
                .secure(secure)
                .sameSite("Strict")
                .path(COOKIE_PATH)
                .maxAge(MAX_AGE_SECONDS)
                .build()
                .toString();
    }

    /** 登出后的清除 cookie（{@code Max-Age=0}），属性与下发时保持一致（含 {@code secure}）。 */
    public static String clearedCookie(boolean secure) {
        return org.springframework.http.ResponseCookie
                .from(COOKIE_NAME, "")
                .httpOnly(true)
                .secure(secure)
                .sameSite("Strict")
                .path(COOKIE_PATH)
                .maxAge(0)
                .build()
                .toString();
    }

    /**
     * 从请求中提取 refresh cookie 值；缺失或空白返回 {@code null}（由服务层按
     * TOKEN_INVALID 幂等处理）。
     */
    public static String extract(HttpServletRequest request) {
        Objects.requireNonNull(request, "request 不能为 null");
        String header = request.getHeader(HttpHeaders.COOKIE);
        if (header == null) {
            return null;
        }
        for (String part : header.split(";")) {
            String trimmed = part.trim();
            if (trimmed.startsWith(COOKIE_NAME + "=")) {
                String value = trimmed.substring((COOKIE_NAME + "=").length());
                return value.isBlank() ? null : value;
            }
        }
        return null;
    }

    /** 形态校验辅助：43 字符 base64url 之外的值交给摘要后按无记录处理。 */
    public static boolean looksLikeToken(String value) {
        return value != null && value.length() == RefreshTokens.TOKEN_LENGTH;
    }
}
