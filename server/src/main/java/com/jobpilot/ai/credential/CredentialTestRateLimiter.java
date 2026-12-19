package com.jobpilot.ai.credential;

import java.time.Clock;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 连接测试的滑动窗口限流（E.24-A §7.6）。
 *
 * <p>与 {@code LoginAttemptLimiter} 同样是单实例内存计数：内测单实例足够，
 * 多实例部署需在网关层追加限流（该限制已在 README「已知限制」登记）。
 *
 * <p>只限制"会向外发起真实请求"的测试端点；保存/读取/删除不限流。
 */
public class CredentialTestRateLimiter {

    private final Clock clock;

    private final int limitPerMinute;

    private final Map<Long, Deque<Long>> attempts = new ConcurrentHashMap<>();

    public CredentialTestRateLimiter(Clock clock, int limitPerMinute) {
        this.clock = clock;
        this.limitPerMinute = Math.max(1, limitPerMinute);
    }

    /** 是否允许本次测试；允许时记录一次尝试。 */
    public boolean tryAcquire(long userId) {
        long now = clock.millis();
        long windowStart = now - 60_000L;
        Deque<Long> window = attempts.computeIfAbsent(userId, id -> new ArrayDeque<>());
        synchronized (window) {
            while (!window.isEmpty() && window.peekFirst() < windowStart) {
                window.pollFirst();
            }
            if (window.size() >= limitPerMinute) {
                return false;
            }
            window.addLast(now);
            return true;
        }
    }
}
