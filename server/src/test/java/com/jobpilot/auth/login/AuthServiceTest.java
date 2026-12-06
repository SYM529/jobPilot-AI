package com.jobpilot.auth.login;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.Optional;
import java.util.concurrent.atomic.AtomicInteger;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.security.crypto.argon2.Argon2PasswordEncoder;

import com.jobpilot.auth.AuthTestFixtures;
import com.jobpilot.auth.password.Argon2PasswordHasher;
import com.jobpilot.auth.password.PasswordHasher;
import com.jobpilot.auth.session.InMemorySessionRepository;
import com.jobpilot.auth.session.SessionService;
import com.jobpilot.auth.token.JwtCodec;
import com.jobpilot.common.api.ApiErrorCode;
import com.jobpilot.common.exception.BusinessException;
import com.jobpilot.user.domain.User;
import com.jobpilot.user.domain.UserStatus;
import com.jobpilot.user.repository.InMemoryUserRepository;
import com.jobpilot.user.repository.UserRepository;

/**
 * 登录服务持久化接入（E.2-C2-b）。
 *
 * <p><b>测试性质声明</b>：使用测试替身仓储验证登录<b>顺序与失败语义</b>（提示词 §三.4 的 6 步）。
 * 真实数据库语义（唯一键、事务、503）属 BLOCKED 的集成测试。
 */
class AuthServiceTest {

    private static final String EMAIL = "user@example.com";
    private static final String PASSWORD = "correct-horse-battery-42";

    private final InMemoryUserRepository userRepository = new InMemoryUserRepository();
    private final InMemorySessionRepository sessionRepository = new InMemorySessionRepository();
    private final RecordingHasher hasher = new RecordingHasher(new Argon2PasswordHasher());
    private final JwtCodec codec = AuthTestFixtures.codec();
    private final AuthService service =
            new AuthService(userRepository, hasher, codec,
                    new SessionService(sessionRepository, userRepository));

    @BeforeEach
    void registerUser() {
        userRepository.insert(EMAIL, "张三", hasher.hash(PASSWORD));
        hasher.verifyCalls.set(0);
    }

    /** 计数哈希器：委托真实 Argon2id，同时记录 verify 次数（验证防枚举的等量计算）。 */
    private static final class RecordingHasher implements PasswordHasher {
        private final PasswordHasher delegate;
        final AtomicInteger verifyCalls = new AtomicInteger();

        RecordingHasher(PasswordHasher delegate) {
            this.delegate = delegate;
        }

        @Override
        public String hash(CharSequence rawPassword) {
            return delegate.hash(rawPassword);
        }

        @Override
        public boolean verify(CharSequence rawPassword, String encodedHash) {
            verifyCalls.incrementAndGet();
            return delegate.verify(rawPassword, encodedHash);
        }

        @Override
        public boolean needsUpgrade(String encodedHash) {
            return delegate.needsUpgrade(encodedHash);
        }
    }

    private BusinessException thrownBy(Runnable action) {
        try {
            action.run();
        } catch (BusinessException ex) {
            return ex;
        }
        throw new AssertionError("本应抛出 BusinessException");
    }

    // ------------------------------------------------------------------
    // 防枚举与失败一致性（提示词 §四）
    // ------------------------------------------------------------------

    @Test
    @DisplayName("「用户不存在」与「密码错误」对外响应完全一致（401 40102，同一文案）")
    void unknownEmail_andWrongPassword_haveIdenticalExternalResponse() {
        BusinessException unknown = thrownBy(() -> service.login("nobody@example.com", PASSWORD));
        BusinessException wrongPassword = thrownBy(() -> service.login(EMAIL, PASSWORD + "-wrong"));

        assertThat(unknown.errorCode()).isEqualTo(ApiErrorCode.INVALID_CREDENTIALS);
        assertThat(unknown.errorCode().code()).isEqualTo(40102);
        assertThat(unknown.getMessage()).isEqualTo(wrongPassword.getMessage());
        assertThat(unknown.errorCode()).isEqualTo(wrongPassword.errorCode());
    }

    @Test
    @DisplayName("用户不存在也执行一次等量 Argon2 验证（防计时枚举）")
    void unknownEmail_stillPerformsArgon2Work() {
        thrownBy(() -> service.login("nobody@example.com", PASSWORD));
        assertThat(hasher.verifyCalls.get()).isEqualTo(1);
    }

    @Test
    @DisplayName("错误密码 → 401 40102")
    void wrongPassword_isInvalidCredentials() {
        assertThat(thrownBy(() -> service.login(EMAIL, PASSWORD + "-x")).errorCode())
                .isEqualTo(ApiErrorCode.INVALID_CREDENTIALS);
    }

    @Test
    @DisplayName("邮箱在查询前被规范化（大小写/空白不产生第二条路径）")
    void emailNormalization_isAppliedBeforeLookup() {
        LoginResult result = service.login("  USER@Example.COM ", PASSWORD);
        assertThat(result.userId()).isPositive();
    }

    // ------------------------------------------------------------------
    // 状态检查顺序（B-06：先密码后状态）
    // ------------------------------------------------------------------

    @Test
    @DisplayName("密码正确但已停用 → 422 42202")
    void disabledAccount_withCorrectPassword_is42202() {
        User user = userRepository.findByEmail(EMAIL).orElseThrow();
        userRepository.seed(
                new User(user.id(), user.email(), user.displayName(),
                        UserStatus.DISABLED, user.createdAt(), null),
                userRepository.findPasswordHashByEmail(EMAIL).orElseThrow());

        BusinessException ex = thrownBy(() -> service.login(EMAIL, PASSWORD));

        assertThat(ex.errorCode()).isEqualTo(ApiErrorCode.ACCOUNT_DISABLED);
        assertThat(ex.errorCode().code()).isEqualTo(42202);
    }

    @Test
    @DisplayName("停用账号 + 错误密码 → 401 而非 422（状态检查必须在密码验证之后）")
    void disabledAccount_withWrongPassword_is401Not422() {
        User user = userRepository.findByEmail(EMAIL).orElseThrow();
        userRepository.seed(
                new User(user.id(), user.email(), user.displayName(),
                        UserStatus.DISABLED, user.createdAt(), null),
                userRepository.findPasswordHashByEmail(EMAIL).orElseThrow());

        assertThat(thrownBy(() -> service.login(EMAIL, PASSWORD + "-x")).errorCode())
                .isEqualTo(ApiErrorCode.INVALID_CREDENTIALS);
    }

    @Test
    @DisplayName("已删除账号（deleted_at 非空）→ 401 等同不存在，不返回 422")
    void deletedAccount_withCorrectPassword_is40102() {
        User user = userRepository.findByEmail(EMAIL).orElseThrow();
        userRepository.seed(
                new User(user.id(), user.email(), user.displayName(),
                        user.status(), user.createdAt(), user.createdAt().plusSeconds(60)),
                userRepository.findPasswordHashByEmail(EMAIL).orElseThrow());

        assertThat(thrownBy(() -> service.login(EMAIL, PASSWORD)).errorCode())
                .isEqualTo(ApiErrorCode.INVALID_CREDENTIALS);
    }

    // ------------------------------------------------------------------
    // 成功路径（第 6 步：全部成功才返回）
    // ------------------------------------------------------------------

    @Test
    @DisplayName("登录成功：access token 可验回 userId、refreshToken 只在内存、会话已创建")
    void success_returnsUsableTokens_andPersistsSession() {
        LoginResult result = service.login(EMAIL, PASSWORD);

        assertThat(result.userId()).isPositive();
        assertThat(codec.verify(result.accessToken())).isEqualTo(result.userId());
        assertThat(result.accessTokenExpiresIn()).isEqualTo(7200L);
        assertThat(result.refreshToken()).hasSize(43);

        // refresh 只存摘要：库里找不到明文
        assertThat(sessionRepository.size()).isEqualTo(1);
        assertThat(sessionRepository.all().get(0).refreshTokenHash())
                .isEqualTo(com.jobpilot.auth.session.RefreshTokens.sha256Hex(result.refreshToken()))
                .isNotEqualTo(result.refreshToken());

        // toString 永不携带令牌材料
        assertThat(result.toString())
                .doesNotContain(result.refreshToken())
                .doesNotContain(result.accessToken())
                .contains("<withheld>");
    }

    @Test
    @DisplayName("低参数历史哈希：登录成功后立即按当前参数重算写回（无感升级）")
    void legacyHash_isUpgradedAfterLogin() {
        // 用弱参数生成"历史"编码串覆盖当前哈希
        String legacy = new Argon2PasswordEncoder(16, 32, 1, 1024, 1).encode(PASSWORD);
        User user = userRepository.findByEmail(EMAIL).orElseThrow();
        userRepository.seed(user, legacy);

        LoginResult result = service.login(EMAIL, PASSWORD);
        assertThat(result.userId()).isEqualTo(user.id());

        String upgraded = userRepository.findPasswordHashByEmail(EMAIL).orElseThrow();
        assertThat(upgraded).startsWith("$argon2id$v=19$m=19456,t=2,p=1$").isNotEqualTo(legacy);
    }

    @Test
    @DisplayName("仓储抛异常（数据库故障）→ 向上冒泡，不返回任何凭据（不伪造成功）")
    void repositoryFailure_neverReturnsSuccess() {
        UserRepository throwing = new UserRepository() {
            @Override public Optional<com.jobpilot.user.domain.User> findById(long id) {
                throw new IllegalStateException("db down");
            }
            @Override public Optional<com.jobpilot.user.domain.User> findByEmail(String normalizedEmail) {
                throw new IllegalStateException("db down");
            }
            @Override public Optional<String> findPasswordHashByEmail(String normalizedEmail) {
                throw new IllegalStateException("db down");
            }
            @Override public com.jobpilot.user.domain.User insert(
                    String normalizedEmail, String displayName, String passwordHash) {
                throw new IllegalStateException("db down");
            }
            @Override public boolean updateDisplayName(long id, String displayName) {
                throw new IllegalStateException("db down");
            }
            @Override public boolean updatePasswordHash(long id, String newPasswordHash) {
                throw new IllegalStateException("db down");
            }
        };
        AuthService broken = new AuthService(throwing, hasher, codec,
                new SessionService(sessionRepository, userRepository));

        assertThatThrownBy(() -> broken.login(EMAIL, PASSWORD))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("db down");
        assertThat(sessionRepository.size()).isZero();
    }
}
