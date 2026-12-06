package com.jobpilot.auth.session;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Duration;
import java.time.Instant;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import com.jobpilot.user.domain.User;
import com.jobpilot.user.repository.InMemoryUserRepository;

/**
 * 会话服务六分类与轮换协议（E.2-C2-b；E.2-C2-c 增补账号状态分支与登出）。
 *
 * <p><b>测试性质声明</b>：本类使用测试替身仓储，验证的是<b>判定逻辑</b>
 * （ADR-002 §6 六分类、§5 的顺序、C1 契约 C-08 的停用分支与 fail-closed）。
 * 行锁、并发竞态、原子消费的数据库级保证属 <b>BLOCKED</b> 的 MySQL 实机测试
 * （ADR-002 §11），不在本类覆盖范围。
 */
class SessionServiceTest {

    private static final Instant BASE = Instant.parse("2026-01-01T00:00:00Z");

    private final InMemorySessionRepository repository = new InMemorySessionRepository();
    private final InMemoryUserRepository userRepository = new InMemoryUserRepository();
    private final SessionService service = new SessionService(repository, userRepository);

    private long nextId = 100;
    private long userSeq = 0;

    /** 预置结果：会话行 + 对应明文令牌（每行独立，互不覆盖）。 */
    private record Seeded(UserSession row, String token) {
    }

    /** 创建一个 active 用户，返回 userId（轮换的账号状态检查需要真实用户行）。 */
    private long newUser() {
        userSeq++;
        return userRepository.insert("u" + userSeq + "@test.example", "用户" + userSeq,
                "$argon2id$v=19$m=19456,t=2,p=1$sessiontest$hash").id();
    }

    /** 创建一个 disabled 用户（C-08 场景）。 */
    private long newDisabledUser() {
        long id = newUser();
        User active = userRepository.findById(id).orElseThrow();
        userRepository.seed(
                new User(id, active.email(), active.displayName(),
                        com.jobpilot.user.domain.UserStatus.DISABLED, active.createdAt(), null),
                "$argon2id$v=19$m=19456,t=2,p=1$sessiontest$hash");
        return id;
    }

    /** 创建一个已软删除用户。 */
    private long newDeletedUser() {
        long id = newUser();
        User active = userRepository.findById(id).orElseThrow();
        userRepository.seed(
                new User(id, active.email(), active.displayName(),
                        active.status(), active.createdAt(), active.createdAt().plusSeconds(60)),
                "$argon2id$v=19$m=19456,t=2,p=1$sessiontest$hash");
        return id;
    }

    /** 预置一行会话；参数允许为 null（表示该列 NULL）。 */
    private Seeded seed(
            long userId, String familyId, int version, Long rotatedFrom,
            Duration expiresIn, Duration familyIn,
            Instant revokedAt, String revokeReason) {
        String token = RefreshTokens.generate();
        Instant now = repository.dbNow();
        UserSession row = new UserSession(
                ++nextId, userId, familyId, RefreshTokens.sha256Hex(token), version,
                familyIn == null ? null : now.plus(familyIn),
                now.minus(Duration.ofMinutes(5)),
                expiresIn == null ? null : now.plus(expiresIn),
                null, rotatedFrom, null, null, null,
                revokedAt, revokeReason, now);
        repository.seed(row);
        return new Seeded(row, token);
    }

    @Test
    @DisplayName("空白 / null 令牌 → TOKEN_INVALID")
    void blankToken_isInvalid() {
        assertThat(service.rotate(null).classification()).isEqualTo(RefreshClassification.TOKEN_INVALID);
        assertThat(service.rotate("  ").classification()).isEqualTo(RefreshClassification.TOKEN_INVALID);
    }

    @Test
    @DisplayName("未知哈希 → TOKEN_INVALID，且不撤销任何既有会话（不误伤）")
    void unknownHash_isInvalid_andRevokesNothing() {
        long user = newUser();
        UserSession other = seed(user, "f1", 0, null,
                Duration.ofDays(30), Duration.ofDays(90), null, null).row();

        RotationOutcome outcome = service.rotate(RefreshTokens.generate());

        assertThat(outcome.classification()).isEqualTo(RefreshClassification.TOKEN_INVALID);
        assertThat(repository.byId(other.id()).orElseThrow().isRevoked()).isFalse();
    }

    @Test
    @DisplayName("有效令牌 → ROTATED：新令牌只存哈希、version+1、family 上限原样继承")
    void activeSession_rotates() {
        long user = newUser();
        Seeded old = seed(user, "f1", 3, 88L, Duration.ofDays(30), Duration.ofDays(90), null, null);

        RotationOutcome outcome = service.rotate(old.token());

        assertThat(outcome.classification()).isEqualTo(RefreshClassification.ROTATED);
        assertThat(outcome.userId()).isEqualTo(user);
        assertThat(outcome.familyId()).isEqualTo("f1");
        assertThat(outcome.newRefreshToken()).hasSize(RefreshTokens.TOKEN_LENGTH);

        // 库中只保存 SHA-256 摘要，明文令牌不落库
        UserSession inserted = repository.byId(outcome.newSessionId()).orElseThrow();
        assertThat(inserted.refreshTokenHash())
                .isEqualTo(RefreshTokens.sha256Hex(outcome.newRefreshToken()))
                .isNotEqualTo(outcome.newRefreshToken());
        assertThat(inserted.tokenVersion()).isEqualTo(4);
        assertThat(inserted.rotatedFromId()).isEqualTo(old.row().id());
        assertThat(inserted.familyExpiresAt()).isEqualTo(old.row().familyExpiresAt());
        // 滑动过期不晚于 family 绝对上限
        assertThat(inserted.expiresAt()).isBeforeOrEqualTo(inserted.familyExpiresAt());

        // 旧行被标记 rotated
        UserSession consumed = repository.byId(old.row().id()).orElseThrow();
        assertThat(consumed.isRevoked()).isTrue();
        assertThat(consumed.revokeReason()).isEqualTo("rotated");
    }

    @Test
    @DisplayName("10 秒窗口内再次使用 → CONCURRENT_REFRESH（409 语义），family 不被撤销")
    void rotatedWithinWindow_isConcurrent_familyNotRevoked() {
        long user = newUser();
        Seeded first = seed(user, "f1", 0, null,
                Duration.ofDays(30), Duration.ofDays(90), null, null);
        // family 内的"另一台设备"令牌，用于观察是否被误伤
        repository.setDbNow(BASE.plusSeconds(1));
        Seeded otherDevice = seed(user, "f1", 1, first.row().id(),
                Duration.ofDays(30), Duration.ofDays(90), null, null);

        assertThat(service.rotate(first.token()).classification())
                .isEqualTo(RefreshClassification.ROTATED);

        // 刚轮换完（revoked_at == db_now，窗口内）立即重放同一令牌
        RotationOutcome second = service.rotate(first.token());
        assertThat(second.classification()).isEqualTo(RefreshClassification.CONCURRENT_REFRESH);

        // family 未被撤销：另一台设备的令牌仍然有效
        assertThat(repository.byId(otherDevice.row().id()).orElseThrow().isRevoked()).isFalse();
    }

    @Test
    @DisplayName("超 10 秒重放 → TOKEN_REUSED（401 语义），family 整体撤销（reuse_detected）")
    void replayedBeyondWindow_revokesWholeFamily() {
        long user = newUser();
        Seeded old = seed(user, "f1", 0, null,
                Duration.ofDays(30), Duration.ofDays(90), null, null);
        repository.setDbNow(BASE.plusSeconds(1));
        Seeded otherDevice = seed(user, "f1", 1, old.row().id(),
                Duration.ofDays(30), Duration.ofDays(90), null, null);

        assertThat(service.rotate(old.token()).classification())
                .isEqualTo(RefreshClassification.ROTATED);

        // 时间推进 11 秒后重放：判 TOKEN_REUSED
        repository.advance(Duration.ofSeconds(11));
        RotationOutcome replayed = service.rotate(old.token());
        assertThat(replayed.classification()).isEqualTo(RefreshClassification.TOKEN_REUSED);

        // family 全部撤销，原因 reuse_detected
        assertThat(repository.byId(otherDevice.row().id()).orElseThrow().revokeReason())
                .isEqualTo("reuse_detected");
        assertThat(repository.byId(old.row().id()).orElseThrow().revokeReason())
                .isEqualTo("rotated");
    }

    @Test
    @DisplayName("logout 撤销原因 → TOKEN_REVOKED")
    void logoutReason_isRevoked() {
        long user = newUser();
        Seeded seeded = seed(user, "f1", 0, null, Duration.ofDays(30), Duration.ofDays(90),
                BASE.minusSeconds(1), "logout");
        assertThat(service.rotate(seeded.token()).classification())
                .isEqualTo(RefreshClassification.TOKEN_REVOKED);
    }

    @Test
    @DisplayName("未认知的撤销原因 → 按 TOKEN_REVOKED 处理（fail-closed，不猜测）")
    void unknownRevokedReason_isRevoked_failClosed() {
        long user = newUser();
        Seeded seeded = seed(user, "f1", 0, null, Duration.ofDays(30), Duration.ofDays(90),
                BASE.minusSeconds(1), "weird-reason");
        assertThat(service.rotate(seeded.token()).classification())
                .isEqualTo(RefreshClassification.TOKEN_REVOKED);
    }

    @Test
    @DisplayName("单令牌过期 → TOKEN_EXPIRED，行不被撤销")
    void expiredToken_isExpired_notRevoked() {
        long user = newUser();
        Seeded seeded = seed(user, "f1", 0, null,
                Duration.ofSeconds(-1), Duration.ofDays(90), null, null);

        assertThat(service.rotate(seeded.token()).classification())
                .isEqualTo(RefreshClassification.TOKEN_EXPIRED);
        assertThat(repository.byId(seeded.row().id()).orElseThrow().isRevoked()).isFalse();
    }

    @Test
    @DisplayName("family 绝对上限到期 → TOKEN_EXPIRED（即使单令牌未过期）")
    void familyExpired_isExpired() {
        long user = newUser();
        Seeded seeded = seed(user, "f1", 0, null,
                Duration.ofDays(30), Duration.ofSeconds(-1), null, null);

        assertThat(service.rotate(seeded.token()).classification())
                .isEqualTo(RefreshClassification.TOKEN_EXPIRED);
    }

    @Test
    @DisplayName("C-08：停用账号轮换 → ACCOUNT_DISABLED（422 语义），不签发不消费，family 撤销（admin）")
    void disabledAccount_rotation_isRejected_andFamilyRevoked() {
        long user = newDisabledUser();
        Seeded first = seed(user, "f1", 0, null,
                Duration.ofDays(30), Duration.ofDays(90), null, null);
        repository.setDbNow(BASE.plusSeconds(1));
        Seeded otherDevice = seed(user, "f1", 1, first.row().id(),
                Duration.ofDays(30), Duration.ofDays(90), null, null);

        RotationOutcome outcome = service.rotate(first.token());

        assertThat(outcome.classification()).isEqualTo(RefreshClassification.ACCOUNT_DISABLED);
        // 不消费本令牌（仍是原状），不签发新令牌
        assertThat(repository.size()).isEqualTo(2);
        // family 整体撤销，原因 admin
        assertThat(repository.byId(first.row().id()).orElseThrow().revokeReason()).isEqualTo("admin");
        assertThat(repository.byId(otherDevice.row().id()).orElseThrow().revokeReason()).isEqualTo("admin");
    }

    @Test
    @DisplayName("已软删除账号轮换 → 视为无效（401 40103），不撤销（不误伤信息）")
    void deletedAccount_rotation_isInvalid() {
        long user = newDeletedUser();
        Seeded seeded = seed(user, "f1", 0, null,
                Duration.ofDays(30), Duration.ofDays(90), null, null);

        RotationOutcome outcome = service.rotate(seeded.token());

        assertThat(outcome.classification()).isEqualTo(RefreshClassification.TOKEN_INVALID);
        // 不签发、不消费
        assertThat(repository.size()).isEqualTo(1);
    }

    @Test
    @DisplayName("原子消费未命中（affected=0）→ 抛异常回滚，绝不返回 ROTATED 假成功")
    void consumeMiss_neverFakesSuccess() {
        long user = newUser();
        Seeded seeded = seed(user, "f1", 0, null,
                Duration.ofDays(30), Duration.ofDays(90), null, null);
        repository.failNextConsume = true;

        assertThatThrownBy(() -> service.rotate(seeded.token()))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("原子消费");
        // 没有插入任何新行
        assertThat(repository.size()).isEqualTo(1);
    }

    @Test
    @DisplayName("createSession：version=0、库中只存哈希、family 90 天")
    void createSession_storesHashOnly() {
        long user = newUser();
        SessionService.CreatedSession created = service.createSession(user);

        assertThat(created.refreshToken()).hasSize(RefreshTokens.TOKEN_LENGTH);
        UserSession row = repository.byId(created.sessionId()).orElseThrow();
        assertThat(row.refreshTokenHash())
                .isEqualTo(RefreshTokens.sha256Hex(created.refreshToken()))
                .isNotEqualTo(created.refreshToken());
        assertThat(row.tokenVersion()).isZero();
        assertThat(row.userId()).isEqualTo(user);
        assertThat(row.familyExpiresAt()).isEqualTo(BASE.plus(Duration.ofDays(90)));
        assertThat(row.expiresAt()).isEqualTo(BASE.plus(Duration.ofDays(30)));
    }

    @Test
    @DisplayName("A-4：logoutByRefreshToken 只撤销该用户该会话，幂等可重复调用")
    void logoutByRefreshToken_isTargetedAndIdempotent() {
        long userA = newUser();
        long userB = newUser();
        Seeded mine = seed(userA, "f-a", 0, null,
                Duration.ofDays(30), Duration.ofDays(90), null, null);
        Seeded other = seed(userB, "f-b", 0, null,
                Duration.ofDays(30), Duration.ofDays(90), null, null);

        service.logoutByRefreshToken(mine.token());
        service.logoutByRefreshToken(mine.token()); // 幂等：已撤销再登出仍静默
        service.logoutByRefreshToken(null);         // 幂等：空白令牌
        service.logoutByRefreshToken("garbage");    // 幂等：无记录

        assertThat(repository.byId(mine.row().id()).orElseThrow().revokeReason()).isEqualTo("logout");
        assertThat(repository.byId(other.row().id()).orElseThrow().isRevoked()).isFalse();
    }

    @Test
    @DisplayName("全部设备登出：只影响该用户，其它用户会话不受影响")
    void revokeAllForUser_isolatesUsers() {
        long userA = newUser();
        long userB = newUser();
        Seeded mine = seed(userA, "f-a", 0, null,
                Duration.ofDays(30), Duration.ofDays(90), null, null);
        repository.setDbNow(BASE.plusSeconds(1));
        Seeded other = seed(userB, "f-b", 0, null,
                Duration.ofDays(30), Duration.ofDays(90), null, null);

        int revoked = service.revokeAllForUser(userA);

        assertThat(revoked).isEqualTo(1);
        assertThat(repository.byId(mine.row().id()).orElseThrow().isRevoked()).isTrue();
        assertThat(repository.byId(other.row().id()).orElseThrow().isRevoked()).isFalse();
        // 其它用户的令牌仍可正常轮换
        assertThat(service.rotate(other.token()).classification())
                .isEqualTo(RefreshClassification.ROTATED);
    }

    @Test
    @DisplayName("RotationOutcome / CreatedSession 的 toString 不泄露明文令牌")
    void outcomeToString_withholdsToken() {
        long user = newUser();
        SessionService.CreatedSession created = service.createSession(user);
        UserSession row = repository.byId(created.sessionId()).orElseThrow();
        RotationOutcome rotated = RotationOutcome.rotated(
                user, "f1", created.refreshToken(), row.id(), 1);
        assertThat(rotated.toString())
                .doesNotContain(created.refreshToken())
                .contains("<withheld>");
        assertThat(created.toString()).doesNotContain(created.refreshToken());
    }
}
