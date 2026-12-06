package com.jobpilot.auth.identity;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.function.Consumer;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;

import com.jobpilot.auth.AuthTestFixtures;
import com.jobpilot.auth.token.JwtCodec;

import jakarta.servlet.FilterChain;

/**
 * 过滤器的身份边界（E.2-C2-a）。
 *
 * <p>覆盖提示词§5 第 11 项与 C1 矩阵 E-01/E-02 的"忽略伪造身份"：
 * 请求头 / 查询参数 / 请求体里的 {@code userId} 都不参与身份解析。
 *
 * <p>同时验证 C1 计划 T-5 的"过滤器不访问任何 Repository"——它只有一个 {@link JwtCodec} 依赖。
 */
class JwtAuthenticationFilterTest {

    private static final long USER_ID = 7L;

    private final JwtCodec codec = AuthTestFixtures.codec();

    private final JwtAuthenticationFilter filter = new JwtAuthenticationFilter(codec);

    @AfterEach
    void clearContext() {
        SecurityContextHolder.clearContext();
    }

    private record FilterResult(Authentication insideChain, boolean chainCalled, int status) {
    }

    /** 在过滤器链内部捕获当时的 Authentication，并检查 finally 是否已清空。 */
    private FilterResult run(Consumer<MockHttpServletRequest> customizer) throws Exception {
        MockHttpServletRequest request =
                new MockHttpServletRequest("GET", "/api/v1/users/me");
        customizer.accept(request);
        MockHttpServletResponse response = new MockHttpServletResponse();

        AtomicReference<Authentication> inside = new AtomicReference<>();
        AtomicBoolean called = new AtomicBoolean(false);
        FilterChain chain = (req, res) -> {
            called.set(true);
            inside.set(SecurityContextHolder.getContext().getAuthentication());
        };

        filter.doFilter(request, response, chain);
        return new FilterResult(inside.get(), called.get(), response.getStatus());
    }

    @Test
    @DisplayName("合法 Bearer → 链内身份来自 token.sub，且 finally 清空上下文")
    void validBearer_setsPrincipalFromSubject() throws Exception {
        String token = codec.issue(USER_ID);
        FilterResult result = run(r -> r.addHeader("Authorization", "Bearer " + token));

        assertThat(result.chainCalled()).isTrue();
        assertThat(result.insideChain()).isNotNull();
        assertThat(result.insideChain().getPrincipal()).isEqualTo(USER_ID);
        assertThat(result.insideChain().isAuthenticated()).isTrue();
        // 线程复用前必须清空，否则身份会泄漏给下一个请求
        assertThat(SecurityContextHolder.getContext().getAuthentication()).isNull();
    }

    @Test
    @DisplayName("无 Authorization 头 → 保持匿名，链继续执行（认证判定权在端点）")
    void noAuthHeader_leavesAnonymousAndContinues() throws Exception {
        FilterResult result = run(r -> { });

        assertThat(result.chainCalled()).isTrue();
        assertThat(result.insideChain()).isNull();
        assertThat(result.status()).isNotEqualTo(401);
    }

    @Test
    @DisplayName("无效令牌 → 保持匿名并继续，不在过滤器里返回 401")
    void invalidToken_leavesAnonymousAndContinues() throws Exception {
        FilterResult result = run(r -> r.addHeader("Authorization", "Bearer this.is.garbage"));

        assertThat(result.chainCalled()).isTrue();
        assertThat(result.insideChain()).isNull();
        assertThat(result.status()).isNotEqualTo(401);
    }

    @Test
    @DisplayName("非 Bearer 前缀 / 空令牌 → 忽略")
    void nonBearerOrEmpty_isIgnored() throws Exception {
        assertThat(run(r -> r.addHeader("Authorization", "Basic dXNlcjpwYXNz"))
                .insideChain()).isNull();
        assertThat(run(r -> r.addHeader("Authorization", "Bearer "))
                .insideChain()).isNull();
        assertThat(run(r -> r.addHeader("Authorization", "Bearer    "))
                .insideChain()).isNull();
    }

    @Test
    @DisplayName("E-01/E-02：请求头 / 查询参数 / 请求体伪造 userId 全部被忽略")
    void forgedIdentityInputs_areIgnored() throws Exception {
        String token = codec.issue(USER_ID);
        FilterResult result = run(r -> {
            r.addHeader("Authorization", "Bearer " + token);
            r.addHeader("X-User-Id", "999");
            r.addHeader("X-Current-User", "999");
            r.setParameter("userId", "999");
            r.setContent("{\"userId\":999}".getBytes(StandardCharsets.UTF_8));
        });

        assertThat(result.insideChain()).isNotNull();
        assertThat(result.insideChain().getPrincipal()).isEqualTo(USER_ID);
        assertThat(result.insideChain().getPrincipal()).isNotEqualTo(999L);
    }

    @Test
    @DisplayName("T-5：过滤器只有 JwtCodec 一个依赖，不持有任何 Repository")
    void filter_hasNoRepositoryDependency() {
        assertThat(Arrays.stream(JwtAuthenticationFilter.class.getDeclaredConstructors())
                .flatMap(c -> Arrays.stream(c.getParameterTypes()))
                .toList())
                .containsExactly(JwtCodec.class);

        assertThat(Arrays.stream(JwtAuthenticationFilter.class.getDeclaredFields())
                .map(f -> f.getType().getName())
                .toList())
                .noneMatch(name -> name.contains("Repository") || name.contains("DataSource"));
    }
}
