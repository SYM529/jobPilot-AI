package com.jobpilot.auth.login;

import java.time.Clock;
import java.time.Duration;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.HashMap;
import java.util.Iterator;
import java.util.Map;
import java.util.Objects;

/**
 * 登录失败限流（应用层滑动窗口，E.2-C2-b 加固）。
 *
 * <p><b>为什么需要</b>：{@link AuthService#login} 已做防枚举与恒定耗时，但未限制尝试次数；
 * 攻击者可持续在线暴力破解。本类在<b>失败</b>路径计数，达到阈值后直接拒绝新的登录尝试
 * （429 {@code 42901}），成功登录则清零。
 *
 * <p><b>键的构成</b>：规范化邮箱 + 客户端 IP。只用邮箱会被用来"锁死他人账号"
 * （攻击者故意输错把受害者挡在门外）；只用 IP 则无法阻止分布式尝试。
 *
 * <p><b>边界（如实说明）</b>：计数保存在单实例内存，多实例部署时各实例独立；
 * 需要跨实例一致限流时应在网关层追加 {@code limit_req}。
 */
public final class LoginAttemptLimiter {

    /** 默认窗口内允许的失败次数。 */
    public static final int DEFAULT_MAX_FAILURES = 5;

    /** 默认滑动窗口长度。 */
    public static final Duration DEFAULT_WINDOW = Duration.ofMinutes(5);

    /** 跟踪键上限：超出后清理过期键，避免长期运行内存无界增长。 */
    private static final int MAX_TRACKED_KEYS = 10_000;

    private final int maxFailures;

    private final long windowMillis;

    private final Clock clock;

    private final Map<String, Deque<Long>> failures = new HashMap<>();

    public LoginAttemptLimiter() {
        this(DEFAULT_MAX_FAILURES, DEFAULT_WINDOW, Clock.systemUTC());
    }

    public LoginAttemptLimiter(int maxFailures, Duration window, Clock clock) {
        if (maxFailures <= 0) {
            throw new IllegalArgumentException("maxFailures 必须为正数");
        }
        this.maxFailures = maxFailures;
        this.windowMillis = Objects.requireNonNull(window, "window 不能为 null").toMillis();
        if (windowMillis <= 0) {
            throw new IllegalArgumentException("window 必须为正数");
        }
        this.clock = Objects.requireNonNull(clock, "clock 不能为 null");
    }

    /** 组合限流键；IP 缺失时统一落到 {@code unknown}（仍按邮箱计数）。 */
    public static String key(String normalizedEmail, String clientIp) {
        String ip = (clientIp == null || clientIp.isBlank()) ? "unknown" : clientIp.trim();
        return normalizedEmail + "|" + ip;
    }

    /** 当前键是否已达到失败上限（窗口外的失败自动忽略）。 */
    public synchronized boolean isBlocked(String key) {
        Deque<Long> timestamps = failures.get(key);
        if (timestamps == null) {
            return false;
        }
        prune(timestamps);
        if (timestamps.isEmpty()) {
            failures.remove(key);
            return false;
        }
        return timestamps.size() >= maxFailures;
    }

    /** 记录一次登录失败。 */
    public synchronized void recordFailure(String key) {
        evictIfNeeded();
        Deque<Long> timestamps = failures.computeIfAbsent(key, ignored -> new ArrayDeque<>());
        timestamps.addLast(clock.millis());
        prune(timestamps);
        // 只保留最近 maxFailures 条：isBlocked 只判断是否达到上限，队列无需继续增长
        while (timestamps.size() > maxFailures) {
            timestamps.pollFirst();
        }
    }

    /** 登录成功后清零该键。 */
    public synchronized void reset(String key) {
        failures.remove(key);
    }

    private void prune(Deque<Long> timestamps) {
        long cutoff = clock.millis() - windowMillis;
        while (!timestamps.isEmpty() && timestamps.peekFirst() <= cutoff) {
            timestamps.pollFirst();
        }
    }

    private void evictIfNeeded() {
        if (failures.size() < MAX_TRACKED_KEYS) {
            return;
        }
        Iterator<Map.Entry<String, Deque<Long>>> iterator = failures.entrySet().iterator();
        while (iterator.hasNext()) {
            Deque<Long> timestamps = iterator.next().getValue();
            prune(timestamps);
            if (timestamps.isEmpty()) {
                iterator.remove();
            }
        }
        if (failures.size() >= MAX_TRACKED_KEYS) {
            // 仍满：整体清空，保证内存有界。攻击者可用大量不同邮箱制造条目，
            // 但不能让进程内存无界增长；清空只会短暂放宽限流，不构成放行漏洞。
            failures.clear();
        }
    }
}
