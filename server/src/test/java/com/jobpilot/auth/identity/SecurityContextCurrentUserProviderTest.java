package com.jobpilot.auth.identity;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.lang.reflect.Field;
import java.util.Arrays;
import java.util.List;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;

import com.jobpilot.user.service.IdentityUnavailableException;

/**
 * T-4 / 提示词§5 第 11~12 项：可信身份边界（E.2-C2-a）。
 *
 * <p>核心结论：userId <b>只能</b>来自已验证的 {@code SecurityContext} 主体；
 * 未认证 = 401，认证组件未装配 = 503，两者不可混用，且绝不返回编造的用户。
 */
class SecurityContextCurrentUserProviderTest {

    @AfterEach
    void clearContext() {
        SecurityContextHolder.clearContext();
    }

    private static void setPrincipal(Object principal, boolean authenticated) {
        Authentication authentication = authenticated
                ? UsernamePasswordAuthenticationToken.authenticated(principal, null, List.of())
                : new UsernamePasswordAuthenticationToken(principal, null);
        SecurityContextHolder.getContext().setAuthentication(authentication);
    }

    @Test
    @DisplayName("11/12. 认证组件未装配 → 503 语义的 IdentityUnavailableException，而非伪造身份")
    void unconfigured_throwsIdentityUnavailable() {
        SecurityContextCurrentUserProvider provider =
                new SecurityContextCurrentUserProvider(false);

        // 即便此时上下文里"恰好"塞了一个身份，也不能采信
        setPrincipal(999L, true);

        assertThatThrownBy(provider::requireCurrentUserId)
                .isInstanceOf(IdentityUnavailableException.class)
                .isNotInstanceOf(UnauthenticatedException.class)
                .hasMessageContaining("认证组件未配置");
    }

    @Test
    @DisplayName("12. 组件已装配但本次请求未认证 → 401 语义的 UnauthenticatedException")
    void configuredButAnonymous_throwsUnauthenticated() {
        SecurityContextCurrentUserProvider provider =
                new SecurityContextCurrentUserProvider(true);

        assertThatThrownBy(provider::requireCurrentUserId)
                .isInstanceOf(UnauthenticatedException.class)
                .isNotInstanceOf(IdentityUnavailableException.class);
    }

    @Test
    @DisplayName("11. 已认证且 principal 为 Long → 返回该 userId")
    void configuredWithValidPrincipal_returnsUserId() {
        setPrincipal(7L, true);
        SecurityContextCurrentUserProvider provider =
                new SecurityContextCurrentUserProvider(true);

        assertThat(provider.requireCurrentUserId()).isEqualTo(7L);
    }

    @Test
    @DisplayName("12. Authentication 存在但未认证（isAuthenticated=false）→ 拒绝")
    void notAuthenticatedAuthentication_isRejected() {
        setPrincipal(7L, false);
        SecurityContextCurrentUserProvider provider =
                new SecurityContextCurrentUserProvider(true);

        assertThatThrownBy(provider::requireCurrentUserId)
                .isInstanceOf(UnauthenticatedException.class);
    }

    @Test
    @DisplayName("11. principal 类型/取值异常一律按未认证处理，绝不猜测")
    void invalidPrincipal_isRejected() {
        SecurityContextCurrentUserProvider provider =
                new SecurityContextCurrentUserProvider(true);

        Object[] badPrincipals = {"7", "anonymousUser", Integer.valueOf(7), 7.0d, -1L, 0L, null};
        for (Object principal : badPrincipals) {
            setPrincipal(principal, true);
            assertThatThrownBy(provider::requireCurrentUserId)
                    .as("principal=%s 不应被采信", principal)
                    .isInstanceOf(UnauthenticatedException.class);
        }
    }

    @Test
    @DisplayName("11. 结构性守护：Provider 只依赖一个 boolean，不持有请求对象")
    void provider_hasNoRequestDependency() {
        Field[] fields = SecurityContextCurrentUserProvider.class.getDeclaredFields();
        assertThat(fields).hasSize(1);
        assertThat(fields[0].getType()).isEqualTo(boolean.class);

        // 构造器只有 boolean，没有任何 HttpServletRequest / 请求体 / 查询参数入口
        assertThat(Arrays.stream(SecurityContextCurrentUserProvider.class.getDeclaredConstructors())
                .flatMap(c -> Arrays.stream(c.getParameterTypes()))
                .toList())
                .containsExactly(boolean.class);

        assertThat(Arrays.stream(fields)
                .map(f -> f.getType().getName())
                .toList())
                .noneMatch(name -> name.contains("HttpServletRequest")
                        || name.contains("ServletRequest")
                        || name.contains("Repository"));
    }
}
