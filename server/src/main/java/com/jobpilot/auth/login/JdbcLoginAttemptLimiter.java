package com.jobpilot.auth.login;

import java.time.Clock;
import java.time.Duration;
import java.util.Objects;
import java.util.concurrent.atomic.AtomicLong;

import org.springframework.jdbc.core.JdbcTemplate;

/**
 * 登录失败限流的 JDBC 共享实现（P2-4 多实例共享，MySQL {@code login_attempts} 表 / V25）。
 *
 * <p><b>语义</b>：与 {@link InMemoryLoginAttemptLimiter} 一致的<b>滑动窗口</b>——
 * 每次失败写入一行 {@code (limiter_key, failed_at_ms)}；{@link #isBlocked} 统计
 * 窗口内（{@code failed_at_ms > now - window}）的行数是否达到阈值；成功后按 key 删除。
 * 多个实例连接同一数据库时看到同一份计数，不再各自为政。
 *
 * <p><b>并发与边界</b>：
 * <ul>
 *   <li>写入为单行 INSERT（原子）；读取为 COUNT 查询。与内存版一样，
 *       {@code isBlocked} 与 {@code recordFailure} 是两次独立调用，极端并发下
 *       在途请求可能略超阈值，不会漏拦持续尝试；</li>
 *   <li>每次 {@code recordFailure} 先清理该 key 的过期行，避免单 key 无限增长；
 *       每 {@value #CLEANUP_EVERY_WRITES} 次写入额外清理一批全局过期行
 *       （{@code LIMIT 500}，按 {@code failed_at_ms} 索引），避免废弃 key 长期占用；</li>
 *   <li>时间统一用 {@code Clock} 毫秒（BIGINT），与服务器时区解耦。</li>
 * </ul>
 */
public final class JdbcLoginAttemptLimiter implements LoginAttemptLimiter {

    private static final String COUNT_SQL =
            "SELECT COUNT(*) FROM login_attempts WHERE limiter_key = ? AND failed_at_ms > ?";
    private static final String DELETE_KEY_EXPIRED_SQL =
            "DELETE FROM login_attempts WHERE limiter_key = ? AND failed_at_ms <= ?";
    private static final String INSERT_SQL =
            "INSERT INTO login_attempts (limiter_key, failed_at_ms) VALUES (?, ?)";
    private static final String DELETE_KEY_SQL =
            "DELETE FROM login_attempts WHERE limiter_key = ?";
    private static final String DELETE_GLOBAL_EXPIRED_SQL =
            "DELETE FROM login_attempts WHERE failed_at_ms <= ? LIMIT 500";

    /** 每 N 次失败写入做一次全局过期清理（摊销成本，避免每次写都扫表）。 */
    static final int CLEANUP_EVERY_WRITES = 64;

    private final JdbcTemplate jdbc;

    private final int maxFailures;

    private final long windowMillis;

    private final Clock clock;

    private final AtomicLong writes = new AtomicLong();

    public JdbcLoginAttemptLimiter(JdbcTemplate jdbc) {
        this(jdbc, DEFAULT_MAX_FAILURES, DEFAULT_WINDOW, Clock.systemUTC());
    }

    JdbcLoginAttemptLimiter(JdbcTemplate jdbc, int maxFailures, Duration window, Clock clock) {
        this.jdbc = Objects.requireNonNull(jdbc, "jdbc 不能为 null");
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

    @Override
    public boolean isBlocked(String key) {
        long cutoff = clock.millis() - windowMillis;
        Long count = jdbc.queryForObject(COUNT_SQL, Long.class, key, cutoff);
        return count != null && count >= maxFailures;
    }

    @Override
    public void recordFailure(String key) {
        long now = clock.millis();
        long cutoff = now - windowMillis;
        jdbc.update(DELETE_KEY_EXPIRED_SQL, key, cutoff);
        jdbc.update(INSERT_SQL, key, now);
        if (writes.incrementAndGet() % CLEANUP_EVERY_WRITES == 0) {
            jdbc.update(DELETE_GLOBAL_EXPIRED_SQL, cutoff);
        }
    }

    @Override
    public void reset(String key) {
        jdbc.update(DELETE_KEY_SQL, key);
    }
}
