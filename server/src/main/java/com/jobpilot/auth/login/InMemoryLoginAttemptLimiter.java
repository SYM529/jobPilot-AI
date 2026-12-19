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
 * 登录失败限流的内存实现（应用层滑动窗口，E.2-C2-b 加固）。
 *
 * <p><b>边界（如实说明）</b>：计数保存在单实例内存，多实例部署时各实例独立；
 * 多实例一致限流请使用 {@link JdbcLoginAttemptLimiter}（{@code app.auth.login-limiter.mode=jdbc}）。
 */
public final class InMemoryLoginAttemptLimiter implements LoginAttemptLimiter {

    /** 跟踪键上限：超出后清理过期键，避免长期运行内存无界增长。 */
    private static final int MAX_TRACKED_KEYS = 10_000;

    private final int maxFailures;

    private final long windowMillis;

    private final Clock clock;

    private final Map<String, Deque<Long>> failures = new HashMap<>();

    public InMemoryLoginAttemptLimiter() {
        this(DEFAULT_MAX_FAILURES, DEFAULT_WINDOW, Clock.systemUTC());
    }

    public InMemoryLoginAttemptLimiter(int maxFailures, Duration window, Clock clock) {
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

    /** 当前键是否已达到失败上限（窗口外的失败自动忽略）。 */
    @Override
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
    @Override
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
    @Override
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
