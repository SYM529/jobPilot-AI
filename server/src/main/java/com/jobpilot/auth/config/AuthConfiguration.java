package com.jobpilot.auth.config;

import java.time.Clock;

import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.jdbc.core.JdbcTemplate;

import com.jobpilot.auth.identity.SecurityContextCurrentUserProvider;
import com.jobpilot.auth.login.AuthService;
import com.jobpilot.auth.login.InMemoryLoginAttemptLimiter;
import com.jobpilot.auth.login.JdbcLoginAttemptLimiter;
import com.jobpilot.auth.login.LoginAttemptLimiter;
import com.jobpilot.auth.password.Argon2PasswordHasher;
import com.jobpilot.auth.password.PasswordHasher;
import com.jobpilot.auth.session.SessionService;
import com.jobpilot.auth.token.JwtCodec;
import com.jobpilot.auth.token.JwtKeyRegistry;
import com.jobpilot.user.repository.UserRepository;
import com.jobpilot.user.service.CurrentUserProvider;

/**
 * 认证装配（E.2-C2-a）。
 *
 * <p><b>刻意不引 {@code spring-boot-starter-security}</b>：那会带来 Boot 的安全自动配置
 * （默认过滤器链、CSRF、登录页），从而改变现有 <b>所有</b>端点的行为。本阶段只需要
 * {@code SecurityContextHolder} 这一个能力，因此只引 {@code spring-security-core} 的类。
 * 已验证：Boot 4.1.3 的 {@code spring-boot-autoconfigure} 中不含任何 security 自动配置类
 * （security 已拆为独立模块 {@code spring-boot-security}，本项目未引入）。
 *
 * <p><b>装配条件</b>：只有配置了 {@code app.auth.jwt.primary-kid} 才创建
 * {@link JwtKeyRegistry} 与 {@link JwtCodec}。未配置时：
 * <ul>
 *   <li>应用<b>仍可启动</b>（健康检查、公开接口不受影响）；</li>
 *   <li>{@link CurrentUserProvider} 走"未装配"分支 → 需要身份的请求得到 <b>503</b>，
 *       而不是被伪造身份。</li>
 * </ul>
 * 而一旦配置了但内容非法，{@link JwtKeyRegistry} 构造异常会让应用<b>启动失败</b>（fail-closed）。
 */
@Configuration
@EnableConfigurationProperties(AuthProperties.class)
public class AuthConfiguration {

    /**
     * 密钥表。构造期完成全部校验（长度、base64、primary 存在性），
     * 非法配置在这里就把启动打断。
     */
    @Bean
    @ConditionalOnProperty(prefix = "app.auth.jwt", name = "primary-kid")
    public JwtKeyRegistry jwtKeyRegistry(AuthProperties properties) {
        AuthProperties.Jwt jwt = properties.getJwt();
        return new JwtKeyRegistry(jwt.getPrimaryKid(), jwt.getKeys());
    }

    /**
     * 令牌编解码。使用 {@link Clock#systemUTC()} —— 与 {@code timestamp} 的 UTC 约定一致；
     * 测试通过直接构造本类注入固定时钟。
     */
    @Bean
    @ConditionalOnProperty(prefix = "app.auth.jwt", name = "primary-kid")
    public JwtCodec jwtCodec(JwtKeyRegistry keyRegistry, AuthProperties properties) {
        AuthProperties.Jwt jwt = properties.getJwt();
        return new JwtCodec(keyRegistry, jwt.getIssuer(), jwt.getAudience(), Clock.systemUTC());
    }

    /**
     * 生产环境唯一的身份提供者。
     *
     * <p>是否"已装配认证"由这里决定并传入：{@code JwtCodec} 存在即已装配。
     * 这样 {@code UserProfileService} 之类的调用方在任何配置下都能拿到一个行为确定的 Bean——
     * 要么给身份，要么给出<b>正确的失败</b>，绝不会静默返回一个编造的用户。
     */
    @Bean
    public CurrentUserProvider currentUserProvider(ObjectProvider<JwtCodec> jwtCodecProvider) {
        return new SecurityContextCurrentUserProvider(jwtCodecProvider.getIfAvailable() != null);
    }

    /**
     * 登录失败限流器（E.2-C2-b 加固 / P2-4 多实例共享）。
     *
     * <p>按 {@code app.auth.login-limiter.mode} 选择存储：
     * <ul>
     *   <li>{@code memory}（默认）：单实例内存，离线测试/本地开发不依赖数据库；</li>
     *   <li>{@code jdbc}：MySQL {@code login_attempts} 表（V25），多实例共享同一份计数。</li>
     * </ul>
     * 无条件可用：即使认证未装配，控制器仍需注入本 Bean（随后以 503 拒绝）。
     */
    @Bean
    @ConditionalOnProperty(prefix = "app.auth.login-limiter", name = "mode",
            havingValue = "memory", matchIfMissing = true)
    public LoginAttemptLimiter inMemoryLoginAttemptLimiter() {
        return new InMemoryLoginAttemptLimiter();
    }

    /** 多实例共享限流（{@code mode=jdbc}）：失败计数落 MySQL，所有实例一致。 */
    @Bean
    @ConditionalOnProperty(prefix = "app.auth.login-limiter", name = "mode", havingValue = "jdbc")
    public LoginAttemptLimiter jdbcLoginAttemptLimiter(JdbcTemplate jdbcTemplate) {
        return new JdbcLoginAttemptLimiter(jdbcTemplate);
    }

    /**
     * 密码哈希器（E.2-C2-b）。不依赖 JWT 配置，无条件注册——它只在被显式调用时才消耗算力，
     * 注册本身无副作用。全应用<b>只有这一个</b> {@code PasswordHasher} Bean，
     * 密码哈希逻辑不允许在别处复制。
     */
    @Bean
    public PasswordHasher passwordHasher() {
        return new Argon2PasswordHasher();
    }

    /**
     * 用户注册服务（E.2-C4，端点契约 A-1）。<b>无条件注册</b>：注册是公开操作，
     * 不依赖 JWT 签名密钥，也不创建任何会话（契约 A-1：不自动登录）——
     * 未配置认证的环境里注册仍应可用（登录会 503，注册不会）。
     */
    @Bean
    public com.jobpilot.user.service.UserRegistrationService userRegistrationService(
            UserRepository userRepository, PasswordHasher passwordHasher) {
        return new com.jobpilot.user.service.UserRegistrationService(userRepository, passwordHasher);
    }

    /**
     * 会话服务（E.2-C2-b）。<b>只在认证已配置时存在</b>：没有签名密钥就没有可用的登录/轮换能力，
     * 这是 fail-closed——缺配置的表现是"没有这个 Bean"，而不是带默认密钥硬撑。
     *
     * <p>依赖 {@link com.jobpilot.auth.session.SessionRepository} 的 JDBC 实现
     * （需要真实数据库；未执行迁移前调用会以数据访问异常失败，绝不返回虚假成功）。
     */
    @Bean
    @ConditionalOnProperty(prefix = "app.auth.jwt", name = "primary-kid")
    public SessionService sessionService(
            com.jobpilot.auth.session.SessionRepository sessionRepository,
            UserRepository userRepository,
            ObjectProvider<com.jobpilot.auth.session.RefreshTokenCipher> cipherProvider) {
        return new SessionService(
                sessionRepository, userRepository, cipherProvider.getIfAvailable());
    }

    /**
     * E.22-A-R3e：幂等暂存加解密。缺 {@code active-kid} 时不创建（幂等能力关闭）；
     * 配置存在但非法（base64/长度/activeKid 不存在）→ 构造失败 = 启动失败（fail-closed）。
     */
    @Bean
    @ConditionalOnProperty(prefix = "app.auth.rotation", name = "active-kid")
    public com.jobpilot.auth.session.RefreshTokenCipher refreshTokenCipher(
            AuthProperties properties) {
        AuthProperties.Rotation rotation = properties.getRotation();
        return com.jobpilot.auth.session.RefreshTokenCipher.fromSpec(
                rotation.getActiveKid(), rotation.getKeys());
    }

    /**
     * 登录服务（E.2-C2-b）。与会话服务同一装配条件；<b>不是</b> HTTP 端点
     * （端点注册属下一阶段授权范围），目前仅供后续控制器与测试显式使用。
     */
    @Bean
    @ConditionalOnProperty(prefix = "app.auth.jwt", name = "primary-kid")
    public AuthService authService(
            UserRepository userRepository,
            PasswordHasher passwordHasher,
            JwtCodec jwtCodec,
            SessionService sessionService) {
        return new AuthService(userRepository, passwordHasher, jwtCodec, sessionService);
    }
}
