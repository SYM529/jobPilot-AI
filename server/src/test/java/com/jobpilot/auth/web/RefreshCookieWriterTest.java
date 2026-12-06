package com.jobpilot.auth.web;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import com.jobpilot.auth.config.AuthProperties;

/**
 * refresh cookie 属性与 Secure 配置（E.2-C2-c1 C3）。
 *
 * <p>契约固定的四个属性（HttpOnly / SameSite=Strict / Path / Max-Age）不受配置影响；
 * 只有 {@code Secure} 由 {@code app.auth.cookie.secure} 控制，且<b>默认 true（fail-closed）</b>。
 */
class RefreshCookieWriterTest {

    @Test
    @DisplayName("契约属性：HttpOnly + SameSite=Strict + Path + Max-Age 固定，不受 secure 影响")
    void contractAttributes_areFixed() {
        String withSecure = RefreshCookieWriter.issuedCookie("token-value", true);
        String withoutSecure = RefreshCookieWriter.issuedCookie("token-value", false);

        for (String cookie : new String[] {withSecure, withoutSecure}) {
            assertThat(cookie)
                    .startsWith("jp_refresh=token-value")
                    .contains("HttpOnly", "SameSite=Strict", "Path=/api/v1/auth", "Max-Age=2592000");
        }
    }

    @Test
    @DisplayName("secure=true：包含 Secure；secure=false：仅省略 Secure，其余属性不变")
    void secureFlag_isConfigurable() {
        assertThat(RefreshCookieWriter.issuedCookie("token-value", true)).contains("Secure");
        assertThat(RefreshCookieWriter.issuedCookie("token-value", false)).doesNotContain("Secure");
    }

    @Test
    @DisplayName("清除 cookie：Max-Age=0，secure 与下发一致，其余契约属性保留")
    void clearedCookie_matchesIssuance() {
        String clearedSecure = RefreshCookieWriter.clearedCookie(true);
        String clearedPlain = RefreshCookieWriter.clearedCookie(false);

        assertThat(clearedSecure)
                .startsWith("jp_refresh=")
                .contains("Max-Age=0", "Path=/api/v1/auth", "HttpOnly", "SameSite=Strict", "Secure");
        assertThat(clearedPlain)
                .contains("Max-Age=0")
                .doesNotContain("Secure");
    }

    @Test
    @DisplayName("fail-closed：AuthProperties 的 cookie.secure 缺省为 true（配置缺失 = 最安全值）")
    void defaultConfig_isSecure() {
        assertThat(new AuthProperties().getCookie().isSecure()).isTrue();

        // 显式关闭才生效（开发环境本地 http 的唯一途径，且必须写进配置）
        AuthProperties properties = new AuthProperties();
        properties.getCookie().setSecure(false);
        assertThat(properties.getCookie().isSecure()).isFalse();
    }
}
