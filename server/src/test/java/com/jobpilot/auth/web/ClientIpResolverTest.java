package com.jobpilot.auth.web;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * 客户端 IP 解析（P1 加固）契约测试。
 *
 * <p>核心不变量：不可信来源伪造的 X-Real-IP 一律忽略，防止绕过登录限流。
 */
class ClientIpResolverTest {

    @Test
    @DisplayName("不可信来源伪造 X-Real-IP 被忽略，回退 socket 地址")
    void ignoresForgedHeaderFromUntrustedPeer() {
        ClientIpResolver resolver = new ClientIpResolver(List.of("127.0.0.1/32", "::1/128"));
        assertThat(resolver.resolve("203.0.113.9", "1.2.3.4")).isEqualTo("203.0.113.9");
    }

    @Test
    @DisplayName("可信代理网段内采信 X-Real-IP")
    void trustsHeaderFromTrustedProxy() {
        ClientIpResolver resolver = new ClientIpResolver(List.of("172.28.0.0/16"));
        assertThat(resolver.resolve("172.28.0.5", "203.0.113.7")).isEqualTo("203.0.113.7");
    }

    @Test
    @DisplayName("可信代理但无头时回退 socket 地址")
    void fallsBackToSocketWhenHeaderMissing() {
        ClientIpResolver resolver = new ClientIpResolver(List.of("127.0.0.1/32"));
        assertThat(resolver.resolve("127.0.0.1", null)).isEqualTo("127.0.0.1");
        assertThat(resolver.resolve("127.0.0.1", "  ")).isEqualTo("127.0.0.1");
    }

    @Test
    @DisplayName("IPv6 回环归一，命中 ::1/128 可信规则")
    void normalizesIpv6Loopback() {
        ClientIpResolver resolver = new ClientIpResolver(List.of("::1/128"));
        assertThat(resolver.resolve("0:0:0:0:0:0:0:1", null)).isEqualTo("::1");
        assertThat(resolver.resolve("0:0:0:0:0:0:0:1", "203.0.113.7")).isEqualTo("203.0.113.7");
    }

    @Test
    @DisplayName("空 socket 地址返回 unknown，不抛异常")
    void blankSocketReturnsUnknown() {
        ClientIpResolver resolver = new ClientIpResolver(List.of("127.0.0.1/32"));
        assertThat(resolver.resolve(null, "1.2.3.4")).isEqualTo("unknown");
    }

    @Test
    @DisplayName("CIDR 边界：网段外相邻 IP 不误判为可信")
    void cidrBoundaryIsExact() {
        ClientIpResolver resolver = new ClientIpResolver(List.of("172.28.0.0/16"));
        // 172.29.x 不在 172.28.0.0/16 内 → 伪造头被忽略
        assertThat(resolver.resolve("172.29.0.5", "203.0.113.7")).isEqualTo("172.29.0.5");
    }
}
