package com.jobpilot.auth.session;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Base64;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import com.jobpilot.user.repository.InMemoryUserRepository;

/**
 * E.22-A-R3e：rotationKey 签发与幂等回放（内存替身验证判定逻辑）。
 *
 * <p>真实行锁 / 两实例并发 / journal 唯一键兜底仍属 MySQL 集成测试（R3e 的 V5/V6/V8）。
 */
class SessionServiceIdempotencyTest {

    private static final String KEY = Base64.getEncoder().encodeToString(
            "0123456789abcdef0123456789abcdef".getBytes(StandardCharsets.US_ASCII));

    private final InMemorySessionRepository repository = new InMemorySessionRepository();
    private final InMemoryUserRepository users = new InMemoryUserRepository();
    private final RefreshTokenCipher cipher = RefreshTokenCipher.fromSpec("k1", "k1:" + KEY);
    private final SessionService service = new SessionService(repository, users, cipher);

    private long newUser() {
        return users.insert("rotation@test.example", "轮换用户",
                "$argon2id$v=19$m=19456,t=2,p=1$rotationtest$hash").id();
    }

    @Test
    @DisplayName("登录：签发 43 字符 rotationKey，family 行存其 SHA-256")
    void createSession_issuesRotationKey() {
        long user = newUser();
        SessionService.CreatedSession created = service.createSession(user);

        assertThat(created.rotationKey()).hasSize(43).matches("[A-Za-z0-9_-]{43}");
        RefreshFamily family = repository.findFamily(
                repository.all().stream()
                        .filter(r -> r.id() == created.sessionId())
                        .findFirst().orElseThrow().familyId()).orElseThrow();
        assertThat(family.rotationKeyHash()).isEqualTo(RefreshTokens.sha256Hex(created.rotationKey()));
        assertThat(family.isRevoked()).isFalse();
    }

    @Test
    @DisplayName("同旧 token + 同 rotationKey 重放 → 同一后继 refresh token")
    void sameKey_replaysSameSuccessor() {
        SessionService.CreatedSession created = service.createSession(newUser());

        RotationOutcome first = service.rotate(created.refreshToken(), created.rotationKey());
        RotationOutcome replay = service.rotate(created.refreshToken(), created.rotationKey());

        assertThat(first.classification()).isEqualTo(RefreshClassification.ROTATED);
        assertThat(replay.classification()).isEqualTo(RefreshClassification.ROTATED);
        assertThat(replay.newRefreshToken()).isEqualTo(first.newRefreshToken());
        assertThat(replay.newSessionId()).isEqualTo(first.newSessionId());
    }

    @Test
    @DisplayName("同旧 token + 不同 rotationKey → 409 并发，family 不撤销")
    void differentKey_isConcurrent_andKeepsFamily() {
        SessionService.CreatedSession created = service.createSession(newUser());
        String family = repository.all().stream()
                .filter(r -> r.id() == created.sessionId()).findFirst().orElseThrow().familyId();
        service.rotate(created.refreshToken(), created.rotationKey());

        RotationOutcome outcome = service.rotate(created.refreshToken(), RefreshTokens.generate());

        assertThat(outcome.classification()).isEqualTo(RefreshClassification.CONCURRENT_REFRESH);
        assertThat(repository.findFamily(family).orElseThrow().isRevoked()).isFalse();
    }

    @Test
    @DisplayName("格式非法的头按缺头处理 → 409 并发")
    void malformedKey_isTreatedAsAbsent() {
        SessionService.CreatedSession created = service.createSession(newUser());
        service.rotate(created.refreshToken(), created.rotationKey());

        RotationOutcome outcome = service.rotate(created.refreshToken(), "not-a-valid-key");

        assertThat(outcome.classification()).isEqualTo(RefreshClassification.CONCURRENT_REFRESH);
    }

    @Test
    @DisplayName("10s 边界含端点：10.000s 仍回放；10.001s → TOKEN_REUSED")
    void windowBoundary() {
        SessionService.CreatedSession created = service.createSession(newUser());
        service.rotate(created.refreshToken(), created.rotationKey());

        repository.advance(Duration.ofSeconds(10));
        assertThat(service.rotate(created.refreshToken(), created.rotationKey()).classification())
                .isEqualTo(RefreshClassification.ROTATED);

        repository.advance(Duration.ofMillis(1));
        assertThat(service.rotate(created.refreshToken(), created.rotationKey()).classification())
                .isEqualTo(RefreshClassification.TOKEN_REUSED);
    }

    @Test
    @DisplayName("历史 family（rotation_key_hash=NULL）→ 不写 journal，重放退化为 409")
    void legacyFamily_fallsBack() {
        long user = newUser();
        String token = RefreshTokens.generate();
        repository.insertFamily(user, "legacy-family", null);
        repository.insertInitialSession(user, "legacy-family", RefreshTokens.sha256Hex(token));

        RotationOutcome first = service.rotate(token, RefreshTokens.generate());
        RotationOutcome replay = service.rotate(token, RefreshTokens.generate());

        assertThat(first.classification()).isEqualTo(RefreshClassification.ROTATED);
        assertThat(replay.classification()).isEqualTo(RefreshClassification.CONCURRENT_REFRESH);
    }

    @Test
    @DisplayName("family 有 key 但实例无密钥表 → fail closed（500），不回退 409")
    void keyedFamily_withoutCipher_failsClosed() {
        long user = newUser();
        String rotationKey = RefreshTokens.generate();
        String token = RefreshTokens.generate();
        repository.insertFamily(user, "keyed-family", RefreshTokens.sha256Hex(rotationKey));
        repository.insertInitialSession(user, "keyed-family", RefreshTokens.sha256Hex(token));

        SessionService withoutCipher = new SessionService(repository, users);

        assertThatThrownBy(() -> withoutCipher.rotate(token, rotationKey))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("rotation cipher unavailable");
    }
}
