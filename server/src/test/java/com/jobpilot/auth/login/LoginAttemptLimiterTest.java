package com.jobpilot.auth.login;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/** 登录失败限流：窗口计数、成功后清零、窗口过期解除。 */
class LoginAttemptLimiterTest {

    /** 可推进的测试时钟（避免真实 sleep）。 */
    static final class MutableClock extends Clock {
        private Instant instant = Instant.parse("2026-01-01T00:00:00Z");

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

    private final MutableClock clock = new MutableClock();

    private final LoginAttemptLimiter limiter =
            new InMemoryLoginAttemptLimiter(3, Duration.ofMinutes(5), clock);

    private final String key = LoginAttemptLimiter.key("user@example.com", "10.0.0.1");

    @Test
    @DisplayName("达到失败上限后拒绝，窗口内不自动解除")
    void blocksAfterMaxFailuresWithinWindow() {
        limiter.recordFailure(key);
        limiter.recordFailure(key);
        assertThat(limiter.isBlocked(key)).isFalse();

        limiter.recordFailure(key);
        assertThat(limiter.isBlocked(key)).isTrue();

        clock.advance(Duration.ofMinutes(4));
        assertThat(limiter.isBlocked(key)).isTrue();
    }

    @Test
    @DisplayName("窗口过期后解除限制")
    void unblocksAfterWindowExpires() {
        for (int i = 0; i < 3; i++) {
            limiter.recordFailure(key);
        }
        assertThat(limiter.isBlocked(key)).isTrue();

        clock.advance(Duration.ofMinutes(5).plusSeconds(1));
        assertThat(limiter.isBlocked(key)).isFalse();
    }

    @Test
    @DisplayName("成功登录后清零")
    void resetsAfterSuccessfulLogin() {
        limiter.recordFailure(key);
        limiter.recordFailure(key);
        limiter.recordFailure(key);
        assertThat(limiter.isBlocked(key)).isTrue();

        limiter.reset(key);
        assertThat(limiter.isBlocked(key)).isFalse();
    }

    @Test
    @DisplayName("不同邮箱或 IP 的计数互不影响")
    void keysAreIsolated() {
        for (int i = 0; i < 3; i++) {
            limiter.recordFailure(key);
        }
        assertThat(limiter.isBlocked(key)).isTrue();
        assertThat(limiter.isBlocked(LoginAttemptLimiter.key("user@example.com", "10.0.0.2")))
                .isFalse();
        assertThat(limiter.isBlocked(LoginAttemptLimiter.key("other@example.com", "10.0.0.1")))
                .isFalse();
    }
}
