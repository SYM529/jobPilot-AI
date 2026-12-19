package com.jobpilot.auth.web;

import java.time.Clock;
import java.util.Base64;

import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.web.servlet.FilterRegistrationBean;
import org.springframework.context.annotation.Bean;
import org.springframework.core.Ordered;

import com.jobpilot.auth.AuthTestFixtures;
import com.jobpilot.auth.config.AuthProperties;
import com.jobpilot.auth.identity.JwtAuthenticationFilter;
import com.jobpilot.auth.identity.SecurityContextCurrentUserProvider;
import com.jobpilot.auth.login.AuthService;
import com.jobpilot.auth.password.Argon2PasswordHasher;
import com.jobpilot.auth.password.PasswordHasher;
import com.jobpilot.auth.session.InMemorySessionRepository;
import com.jobpilot.auth.session.RefreshTokenCipher;
import com.jobpilot.auth.session.SessionRepository;
import com.jobpilot.auth.session.SessionService;
import com.jobpilot.auth.token.JwtCodec;
import com.jobpilot.auth.token.JwtKeyRegistry;
import com.jobpilot.user.repository.InMemoryUserRepository;
import com.jobpilot.user.repository.UserRepository;
import com.jobpilot.user.service.CurrentUserProvider;

/**
 * 认证端点测试装配（E.2-C2-c）。
 *
 * <p><b>为什么是 {@code @TestConfiguration} 而不是 {@code @Configuration}</b>：
 * 本类位于 test 源码、且与生产代码同包（{@code com.jobpilot.auth.web}）——
 * 普通 {@code @Configuration} 会被 {@code @SpringBootTest} 的组件扫描拾取，
 * 与生产 {@code AuthConfiguration} 产生 {@code BeanDefinitionOverrideException}
 * （E.2-C4 全量测试实测暴露）。{@code @TestConfiguration} 刻意<b>不被自动扫描</b>，
 * 只经测试类的显式 {@code @Import} 生效——这正是"测试替身绝不能成为生产 Bean"的装配级保障。
 *
 * <p>提供<b>真实服务链</b>（Controller → AuthService → 真 Argon2id + 真 Nimbus JwtCodec
 * + 测试替身仓储），而不是 Mock 服务：HTTP 层测试因此覆盖到「登录成功路径使用真实
 * 服务层调用链」（提示词 §五）。仓储是内存替身——数据库语义仍属 BLOCKED 的集成测试。
 *
 * <p>三个预置账号由 {@link #userRepository()} 注册：active / disabled / deleted 各一，
 * 密码均为 {@link #PASSWORD}。
 */
@TestConfiguration(proxyBeanMethods = false)
public class AuthEndpointTestConfig {

    public static final String ACTIVE_EMAIL = "user@example.com";
    public static final String DISABLED_EMAIL = "disabled@example.com";
    public static final String DELETED_EMAIL = "deleted@example.com";
    public static final String PASSWORD = "correct-horse-battery-42";

    @Bean
    public UserRepository userRepository() {
        InMemoryUserRepository repository = new InMemoryUserRepository();
        Argon2PasswordHasher hasher = new Argon2PasswordHasher();
        // 三个账号全部经 insert 创建（自增 id），再用 seed 覆盖状态——
        // 避免手工 id 与替身自增序列冲突（C4 曾因固定 ID 被注册测试覆盖）
        repository.insert(ACTIVE_EMAIL, "张三", hasher.hash(PASSWORD));
        var disabled = repository.insert(DISABLED_EMAIL, "停用用户", hasher.hash(PASSWORD));
        var deleted = repository.insert(DELETED_EMAIL, "已删除用户", hasher.hash(PASSWORD));

        repository.seed(new com.jobpilot.user.domain.User(
                        disabled.id(), DISABLED_EMAIL, "停用用户",
                        com.jobpilot.user.domain.UserStatus.DISABLED,
                        disabled.createdAt(), null),
                hasher.hash(PASSWORD));
        repository.seed(new com.jobpilot.user.domain.User(
                        deleted.id(), DELETED_EMAIL, "已删除用户",
                        com.jobpilot.user.domain.UserStatus.ACTIVE,
                        deleted.createdAt(), deleted.createdAt().plusSeconds(60)),
                hasher.hash(PASSWORD));
        return repository;
    }

    @Bean
    public SessionRepository sessionRepository() {
        return new InMemorySessionRepository();
    }

    @Bean
    public PasswordHasher passwordHasher() {
        return new Argon2PasswordHasher();
    }

    /** 端点功能测试不验证限流阈值（由 LoginAttemptLimiterTest 覆盖），给足余量避免相互干扰。 */
    @Bean
    public com.jobpilot.auth.login.LoginAttemptLimiter loginAttemptLimiter() {
        return new com.jobpilot.auth.login.InMemoryLoginAttemptLimiter(
                1000, java.time.Duration.ofMinutes(5), Clock.systemUTC());
    }

    @Bean
    public AuthProperties authProperties() {
        AuthProperties properties = new AuthProperties();
        properties.getJwt().setPrimaryKid(AuthTestFixtures.PRIMARY_KID);
        properties.getJwt().getKeys().put(
                AuthTestFixtures.PRIMARY_KID, AuthTestFixtures.b64(AuthTestFixtures.primarySecret()));
        properties.getJwt().getKeys().put(
                AuthTestFixtures.OLD_KID, AuthTestFixtures.b64(AuthTestFixtures.oldSecret()));
        return properties;
    }

    @Bean
    public JwtKeyRegistry jwtKeyRegistry(AuthProperties properties) {
        return new JwtKeyRegistry(properties.getJwt().getPrimaryKid(), properties.getJwt().getKeys());
    }

    @Bean
    public JwtCodec jwtCodec(JwtKeyRegistry keyRegistry, AuthProperties properties) {
        return new JwtCodec(keyRegistry,
                properties.getJwt().getIssuer(), properties.getJwt().getAudience(),
                Clock.systemUTC());
    }

    /**
     * E.22-A-R3e：端点测试启用 rotation 幂等能力（固定测试密钥，仅测试进程内存）。
     */
    @Bean
    public RefreshTokenCipher refreshTokenCipher() {
        String key = Base64.getEncoder().encodeToString(new byte[32]);
        return RefreshTokenCipher.fromSpec("k1", "k1:" + key);
    }

    @Bean
    public SessionService sessionService(
            SessionRepository sessionRepository,
            UserRepository userRepository,
            RefreshTokenCipher refreshTokenCipher) {
        return new SessionService(sessionRepository, userRepository, refreshTokenCipher);
    }

    @Bean
    public AuthService authService(
            UserRepository userRepository,
            PasswordHasher passwordHasher,
            JwtCodec jwtCodec,
            SessionService sessionService) {
        return new AuthService(userRepository, passwordHasher, jwtCodec, sessionService);
    }

    @Bean
    public CurrentUserProvider currentUserProvider() {
        // 认证能力"已装配"的 Provider：无令牌 → 401；生产 fail-closed 的 503 分支
        // 由 MeFailClosedTest 与 AuthConfigurationTest 单独验证
        return new SecurityContextCurrentUserProvider(true);
    }

    @Bean
    public com.jobpilot.user.service.UserRegistrationService userRegistrationService(
            UserRepository userRepository, PasswordHasher passwordHasher) {
        return new com.jobpilot.user.service.UserRegistrationService(userRepository, passwordHasher);
    }

    // jwtAuthenticationFilter Bean 由生产 AuthWebConfiguration 提供（@WebMvcTest 自动加载
    // WebMvcConfigurer 类型；@ConditionalOnProperty 由测试类的 properties 满足）——
    // fixture 不重复定义，否则与生产定义冲突（E.2-C4 实测 BeanDefinitionOverrideException）
}
