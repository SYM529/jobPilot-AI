package com.jobpilot.user.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DuplicateKeyException;

import com.jobpilot.auth.password.Argon2PasswordHasher;
import com.jobpilot.common.api.ApiErrorCode;
import com.jobpilot.common.exception.BusinessException;
import com.jobpilot.auth.session.InMemorySessionRepository;
import com.jobpilot.user.domain.User;
import com.jobpilot.user.domain.UserStatus;
import com.jobpilot.user.repository.InMemoryUserRepository;

/**
 * 注册服务（E.2-C4，端点契约 A-1：已明确且获批准）。
 *
 * <p>纯单元测试：真 Argon2id + 测试替身仓储。并发注册的<b>数据库级</b>唯一性
 * （两线程同时插入同邮箱）属 BLOCKED 集成测试——替身无并发保证，不做也不冒充。
 */
class UserRegistrationServiceTest {

    private final InMemoryUserRepository userRepository = new InMemoryUserRepository();

    private final InMemorySessionRepository sessionRepository = new InMemorySessionRepository();

    private final UserRegistrationService service =
            new UserRegistrationService(userRepository, new Argon2PasswordHasher());

    @BeforeEach
    void cleanSessions() {
        // 注册不创建会话：测试开始即确保为零（结构上也无依赖）
        assertThat(sessionRepository.size()).isZero();
    }

    @Test
    @DisplayName("注册成功：邮箱规范化入库、初始 active、密码以 Argon2id 编码串存储")
    void registerSuccess() {
        User user = service.register("  NewUser@Example.COM ", "correct-horse-42", "李四");

        assertThat(user.email()).isEqualTo("newuser@example.com");
        assertThat(user.status()).isEqualTo(UserStatus.ACTIVE);
        assertThat(user.isDeleted()).isFalse();
        assertThat(user.createdAt()).isNotNull();

        String stored = userRepository.findPasswordHashByEmail("newuser@example.com").orElseThrow();
        assertThat(stored).startsWith("$argon2id$v=19$").isNotEqualTo("correct-horse-42");
    }

    @Test
    @DisplayName("重复邮箱 → 409 40902；不同大小写变体命中同一条唯一键（Q-04 规范化）")
    void duplicateEmail_is40902_includingVariants() {
        service.register("User@Example.com", "correct-horse-42", "甲");
        service.register("other@example.com", "correct-horse-42", "乙");

        assertThatThrownBy(() -> service.register("USER@example.com", "correct-horse-42", "丙"))
                .isInstanceOf(BusinessException.class)
                .satisfies(ex -> assertThat(((BusinessException) ex).errorCode())
                        .isEqualTo(ApiErrorCode.EMAIL_ALREADY_EXISTS));

        // 只有第一个账户被创建（未重复创建；other 是独立邮箱）
        assertThat(userRepository.size()).isEqualTo(2);
    }

    @Test
    @DisplayName("40902 文案面向用户，不含 SQL / 表名 / 异常类名（内部细节不泄露）")
    void duplicateEmailMessage_leaksNoInternalDetails() {
        service.register("a@example.com", "correct-horse-42", "甲");
        try {
            service.register("a@example.com", "correct-horse-42", "乙");
            throw new AssertionError("本应抛出 BusinessException");
        } catch (BusinessException ex) {
            assertThat(ex.getMessage()).isEqualTo("该邮箱已被注册");
            assertThat(ex.getMessage())
                    .doesNotContain("Duplicate", "users", "uk_users_email", "SQL", "Exception");
        }
    }

    @Test
    @DisplayName("注册不创建任何会话 / 令牌（契约 A-1：不自动登录，结构上无依赖）")
    void register_neverCreatesSession() {
        service.register("fresh@example.com", "correct-horse-42", "新用户");
        assertThat(sessionRepository.size()).isZero();
        assertThat(sessionRepository.all()).isEmpty();
    }

    @Test
    @DisplayName("弱密码（<12）被哈希器策略拒绝，仓储零写入（不产生半成品用户）")
    void weakPassword_rejectedWithNoSideEffect() {
        assertThatThrownBy(() -> service.register("weak@example.com", "short", "弱密码"))
                .isInstanceOf(IllegalArgumentException.class);
        assertThat(userRepository.size()).isZero();
    }

    @Test
    @DisplayName("唯一键冲突异常类型为 Spring DuplicateKeyException（与 JDBC 实现同型，服务层单路径处理）")
    void duplicateKeyExceptionType_matchesJdbcImplementation() {
        service.register("dup@example.com", "correct-horse-42", "甲");
        // 直接验证仓储层抛出的类型：并发注册时数据库约束抛同型异常，服务层统一翻译
        assertThatThrownBy(() -> userRepository.insert("dup@example.com", "乙", "any-hash"))
                .isInstanceOf(DuplicateKeyException.class);
    }
}
