package com.jobpilot.auth.login;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.sql.Connection;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.List;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;

import com.jobpilot.testsupport.TestDatabases;

/**
 * 登录失败限流 JDBC 共享实现集成测试（P2-4，真实测试库 `login_attempts` / V25）。
 *
 * <p>覆盖：滑动窗口阈值、窗口滑动后部分过期、成功清零、key 隔离、
 * <b>两个限流器实例共享同一 MySQL 计数</b>（多实例一致性）、过期行清理。
 */
class JdbcLoginAttemptLimiterTest {

    private static volatile boolean dbAvailable = false;

    private JdbcTemplate jdbc;

    private MutableClock clock;

    private JdbcLoginAttemptLimiter limiter;

    @BeforeAll
    static void probeDatabase() {
        try (Connection ignored = TestDatabases.openConnection()) {
            dbAvailable = true;
        } catch (Exception ex) {
            dbAvailable = false;
        }
    }

    @BeforeEach
    void setUp() {
        assumeTrue(dbAvailable, "BLOCKED：MySQL 测试库不可达（V25 迁移是否已执行？）");
        jdbc = new JdbcTemplate(TestDatabases.dataSource());
        clock = new MutableClock(Instant.parse("2026-01-01T00:00:00Z"));
        limiter = new JdbcLoginAttemptLimiter(jdbc, 3, Duration.ofMinutes(5), clock);
        cleanTestRows();
    }

    @AfterEach
    void tearDown() {
        if (jdbc != null) {
            cleanTestRows();
        }
    }

    private void cleanTestRows() {
        jdbc.update("DELETE FROM login_attempts WHERE limiter_key LIKE 'p2-4-test-%'");
    }

    @Test
    @DisplayName("达到失败上限后拒绝；窗口滑动后仅过期部分失效，按剩余计数判断")
    void blocksAndSlidesWindow() {
        String key = "p2-4-test-block";
        limiter.recordFailure(key);
        limiter.recordFailure(key);
        assertThat(limiter.isBlocked(key)).isFalse();

        limiter.recordFailure(key);
        assertThat(limiter.isBlocked(key)).isTrue();

        // t=4min：t0 的 3 条仍在 5 分钟窗口内 → 仍被限
        clock.advance(Duration.ofMinutes(4));
        assertThat(limiter.isBlocked(key)).isTrue();

        // t=4min 追加 1 条，t=6min 时 t0 的 3 条过期，仅剩 t4 的 1 条 → 解除
        limiter.recordFailure(key);
        clock.advance(Duration.ofMinutes(2));
        assertThat(limiter.isBlocked(key)).isFalse();
    }

    @Test
    @DisplayName("登录成功后清零该键计数")
    void resetClearsAttempts() {
        String key = "p2-4-test-reset";
        for (int i = 0; i < 3; i++) {
            limiter.recordFailure(key);
        }
        assertThat(limiter.isBlocked(key)).isTrue();

        limiter.reset(key);
        assertThat(limiter.isBlocked(key)).isFalse();
        assertThat(count(key)).isZero();
    }

    @Test
    @DisplayName("不同邮箱 / IP 的键互不影响")
    void keysAreIsolated() {
        String key = "p2-4-test-iso-a";
        for (int i = 0; i < 3; i++) {
            limiter.recordFailure(key);
        }
        assertThat(limiter.isBlocked(key)).isTrue();
        assertThat(limiter.isBlocked("p2-4-test-iso-b")).isFalse();
    }

    @Test
    @DisplayName("多实例一致性：实例 A 记录失败 → 实例 B 立即判定已限流")
    void sharedBetweenInstances() {
        String key = "p2-4-test-shared";
        // 两个独立 JdbcTemplate（各自连接）模拟两个应用实例，仅共享 MySQL
        JdbcLoginAttemptLimiter instanceA =
                new JdbcLoginAttemptLimiter(new JdbcTemplate(TestDatabases.dataSource()),
                        3, Duration.ofMinutes(5), clock);
        JdbcLoginAttemptLimiter instanceB =
                new JdbcLoginAttemptLimiter(new JdbcTemplate(TestDatabases.dataSource()),
                        3, Duration.ofMinutes(5), clock);

        instanceA.recordFailure(key);
        instanceA.recordFailure(key);
        assertThat(instanceB.isBlocked(key)).isFalse();

        instanceA.recordFailure(key);
        assertThat(instanceB.isBlocked(key)).isTrue();
        assertThat(instanceA.isBlocked(key)).isTrue();

        // B 上成功登录清零 → A 也立即解除
        instanceB.reset(key);
        assertThat(instanceA.isBlocked(key)).isFalse();
    }

    @Test
    @DisplayName("记录失败时清理同键过期行，避免单键行数无限增长")
    void recordFailurePrunesExpiredRowsForSameKey() {
        String key = "p2-4-test-prune";
        long now = clock.millis();
        // 预置 2 条过期行（10 分钟前）
        jdbc.update("INSERT INTO login_attempts (limiter_key, failed_at_ms) VALUES (?, ?)",
                key, now - Duration.ofMinutes(10).toMillis());
        jdbc.update("INSERT INTO login_attempts (limiter_key, failed_at_ms) VALUES (?, ?)",
                key, now - Duration.ofMinutes(10).toMillis());

        limiter.recordFailure(key);

        assertThat(count(key)).isEqualTo(1);
        assertThat(limiter.isBlocked(key)).isFalse();
    }

    private long count(String key) {
        List<Long> rows = jdbc.queryForList(
                "SELECT COUNT(*) FROM login_attempts WHERE limiter_key = ?", Long.class, key);
        return rows.isEmpty() || rows.get(0) == null ? 0L : rows.get(0);
    }

    /** 可推进时钟（避免真实 sleep）。 */
    private static final class MutableClock extends Clock {
        private Instant instant;

        MutableClock(Instant start) {
            this.instant = start;
        }

        void advance(Duration duration) {
            instant = instant.plus(duration);
        }

        @Override
        public ZoneId getZone() {
            return ZoneOffset.UTC;
        }

        @Override
        public Clock withZone(ZoneId zone) {
            return this;
        }

        @Override
        public Instant instant() {
            return instant;
        }
    }
}
