package com.jobpilot.auth.login;

import java.time.Duration;

/**
 * 登录失败限流端口（E.2-C2-b 加固 / P2-4 多实例共享）。
 *
 * <p><b>为什么需要</b>：{@link AuthService#login} 已做防枚举与恒定耗时，但未限制尝试次数；
 * 攻击者可持续在线暴力破解。本端口在<b>失败</b>路径计数，达到阈值后直接拒绝新的登录尝试
 * （429 {@code 42901}），成功登录则清零。
 *
 * <p><b>键的构成</b>：规范化邮箱 + 客户端 IP。只用邮箱会被用来"锁死他人账号"
 * （攻击者故意输错把受害者挡在门外）；只用 IP 则无法阻止分布式尝试。
 *
 * <p><b>实现</b>：
 * <ul>
 *   <li>{@link InMemoryLoginAttemptLimiter}（默认）：单实例内存；离线测试与本地开发零依赖；</li>
 *   <li>{@link JdbcLoginAttemptLimiter}：MySQL {@code login_attempts} 表（V25），
 *       多实例共享同一计数（{@code app.auth.login-limiter.mode=jdbc}）。</li>
 * </ul>
 * 由 {@code AuthConfiguration} 按 {@code app.auth.login-limiter.mode} 选择实现。
 */
public interface LoginAttemptLimiter {

    /** 默认窗口内允许的失败次数。 */
    int DEFAULT_MAX_FAILURES = 5;

    /** 默认滑动窗口长度。 */
    Duration DEFAULT_WINDOW = Duration.ofMinutes(5);

    /** 组合限流键；IP 缺失时统一落到 {@code unknown}（仍按邮箱计数）。 */
    static String key(String normalizedEmail, String clientIp) {
        String ip = (clientIp == null || clientIp.isBlank()) ? "unknown" : clientIp.trim();
        return normalizedEmail + "|" + ip;
    }

    /** 当前键是否已达到失败上限（窗口外的失败自动忽略）。 */
    boolean isBlocked(String key);

    /** 记录一次登录失败。 */
    void recordFailure(String key);

    /** 登录成功后清零该键。 */
    void reset(String key);
}
