package com.jobpilot.auth.config;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;

import com.jobpilot.auth.AuthTestFixtures;
import com.jobpilot.auth.identity.SecurityContextCurrentUserProvider;
import com.jobpilot.auth.identity.UnauthenticatedException;
import com.jobpilot.auth.login.AuthService;
import com.jobpilot.auth.login.InMemoryLoginAttemptLimiter;
import com.jobpilot.auth.login.JdbcLoginAttemptLimiter;
import com.jobpilot.auth.login.LoginAttemptLimiter;
import com.jobpilot.auth.password.PasswordHasher;
import com.jobpilot.auth.session.InMemorySessionRepository;
import com.jobpilot.auth.session.SessionRepository;
import com.jobpilot.auth.session.SessionService;
import com.jobpilot.auth.token.JwtCodec;
import com.jobpilot.user.repository.InMemoryUserRepository;
import com.jobpilot.user.repository.UserRepository;
import com.jobpilot.user.service.CurrentUserProvider;
import com.jobpilot.user.service.IdentityUnavailableException;
import com.jobpilot.user.service.UserRegistrationService;

/**
 * 认证装配与 fail-closed 验证（E.2-C2-a，T-4/T-6）。
 *
 * <p>用 {@link ApplicationContextRunner} 而不是 {@code @SpringBootTest}：
 * 不启动 Web 容器、不创建数据源、不触发 {@code DatabaseVersionGuard}，因此完全离线。
 *
 * <p>三条结论：
 * <ol>
 *   <li>未配置 ⇒ 应用照常启动，但身份请求得到 <b>503</b>（不是伪造身份、不是 401）；</li>
 *   <li>配置合法 ⇒ 装配真实 {@code JwtCodec} 与 {@code CurrentUserProvider}；</li>
 *   <li>配置存在但非法 ⇒ <b>启动失败</b>（fail-closed），绝不带病运行。</li>
 * </ol>
 */
class AuthConfigurationTest {

    private final ApplicationContextRunner runner = new ApplicationContextRunner()
            .withUserConfiguration(AuthConfiguration.class);

    private static String validSecret() {
        return AuthTestFixtures.b64(AuthTestFixtures.primarySecret());
    }

    @Test
    @DisplayName("未配置 primary-kid：不创建 JwtCodec/登录服务，Provider 走 503 分支")
    void withoutPrimaryKid_authenticationIsNotConfigured() {
        runner.withBean(UserRepository.class, InMemoryUserRepository::new)
                .run(context -> {
                    assertThat(context).hasNotFailed();
                    assertThat(context).doesNotHaveBean(JwtCodec.class);
                    assertThat(context).hasSingleBean(CurrentUserProvider.class);
                    // E.2-C2-b：登录/会话服务 fail-closed —— 没有签名密钥就没有登录能力
                    assertThat(context).doesNotHaveBean(AuthService.class);
                    assertThat(context).doesNotHaveBean(SessionService.class);
                    // 密码哈希器不依赖 JWT 配置，仍可用（供注册等非登录路径使用）
                    assertThat(context).hasSingleBean(PasswordHasher.class);
                    // E.2-C4：注册服务无条件注册（公开操作，不依赖签名密钥）
                    assertThat(context).hasSingleBean(UserRegistrationService.class);

                    CurrentUserProvider provider = context.getBean(CurrentUserProvider.class);
                    assertThat(provider).isInstanceOf(SecurityContextCurrentUserProvider.class);
                    assertThatThrownBy(provider::requireCurrentUserId)
                            .isInstanceOf(IdentityUnavailableException.class)
                            .isNotInstanceOf(UnauthenticatedException.class);
                });
    }

    @Test
    @DisplayName("配置合法：装配 JwtCodec 与登录/会话服务（仓储由测试替身提供）")
    void withValidConfig_codecIsCreated() {
        runner.withBean(UserRepository.class, InMemoryUserRepository::new)
                .withBean(SessionRepository.class, InMemorySessionRepository::new)
                .withPropertyValues(
                        "app.auth.jwt.primary-kid=k1",
                        "app.auth.jwt.keys.k1=" + validSecret())
                .run(context -> {
                    assertThat(context).hasNotFailed();
                    assertThat(context).hasSingleBean(JwtCodec.class);
                    assertThat(context).hasSingleBean(CurrentUserProvider.class);
                    // E.2-C2-b：认证已配置 → 登录与轮换能力存在（但端点仍未注册）
                    assertThat(context).hasSingleBean(AuthService.class);
                    assertThat(context).hasSingleBean(SessionService.class);
                    assertThat(context).hasSingleBean(PasswordHasher.class);

                    CurrentUserProvider provider = context.getBean(CurrentUserProvider.class);
                    assertThatThrownBy(provider::requireCurrentUserId)
                            .isInstanceOf(UnauthenticatedException.class)
                            .isNotInstanceOf(IdentityUnavailableException.class);
                });
    }

    @Test
    @DisplayName("配置了 primary-kid 但缺密钥：启动失败（fail-closed）")
    void primaryKidWithoutKeys_failsToStart() {
        runner.withPropertyValues("app.auth.jwt.primary-kid=k1")
                .run(context -> assertThat(context).hasFailed());
    }

    @Test
    @DisplayName("密钥短于 32 字节：启动失败，不静默补齐")
    void shortSecret_failsToStart() {
        runner.withPropertyValues(
                        "app.auth.jwt.primary-kid=k1",
                        "app.auth.jwt.keys.k1="
                                + AuthTestFixtures.b64(AuthTestFixtures.secret(16, 0x11)))
                .run(context -> assertThat(context).hasFailed());
    }

    @Test
    @DisplayName("密钥 base64 非法：启动失败")
    void illegalBase64_failsToStart() {
        runner.withPropertyValues(
                        "app.auth.jwt.primary-kid=k1",
                        "app.auth.jwt.keys.k1=not-valid-base64!!!")
                .run(context -> assertThat(context).hasFailed());
    }

    @Test
    @DisplayName("primary-kid 不在密钥表中：启动失败")
    void primaryKidNotInKeys_failsToStart() {
        runner.withPropertyValues(
                        "app.auth.jwt.primary-kid=k2",
                        "app.auth.jwt.keys.k1=" + validSecret())
                .run(context -> assertThat(context).hasFailed());
    }

    @Test
    @DisplayName("限流器实现按 app.auth.login-limiter.mode 选择：默认内存，jdbc → JDBC 共享")
    void loginAttemptLimiterImplementationSelectedByMode() {
        runner.withBean(UserRepository.class, InMemoryUserRepository::new)
                .run(context -> {
                    assertThat(context).hasNotFailed();
                    assertThat(context).hasSingleBean(LoginAttemptLimiter.class);
                    assertThat(context.getBean(LoginAttemptLimiter.class))
                            .isInstanceOf(InMemoryLoginAttemptLimiter.class);
                });

        runner.withBean(UserRepository.class, InMemoryUserRepository::new)
                .withBean(org.springframework.jdbc.core.JdbcTemplate.class,
                        () -> org.mockito.Mockito.mock(org.springframework.jdbc.core.JdbcTemplate.class))
                .withPropertyValues("app.auth.login-limiter.mode=jdbc")
                .run(context -> {
                    assertThat(context).hasNotFailed();
                    assertThat(context).hasSingleBean(LoginAttemptLimiter.class);
                    assertThat(context.getBean(LoginAttemptLimiter.class))
                            .isInstanceOf(JdbcLoginAttemptLimiter.class);
                });
    }

    @Test
    @DisplayName("issuer / audience 可由配置覆盖，默认值为冻结契约")
    void issuerAndAudience_areConfigurable() {
        assertThat(new AuthProperties().getJwt().getIssuer()).isEqualTo("jobpilot-api");
        assertThat(new AuthProperties().getJwt().getAudience()).isEqualTo("jobpilot-web");
    }
}
