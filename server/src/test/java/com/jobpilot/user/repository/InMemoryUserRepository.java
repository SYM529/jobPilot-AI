package com.jobpilot.user.repository;

import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;

import com.jobpilot.user.domain.User;
import com.jobpilot.user.domain.UserStatus;

/**
 * {@link UserRepository} 的<b>测试替身</b>（E.2-C2-b）。
 *
 * <p><b>明确声明</b>（与 {@code InMemoryUserProfileRepository} 同源约束）：
 * <ul>
 *   <li>位于<b>测试源码</b>，不进入生产包，<b>不是</b>持久化实现；</li>
 *   <li>没有事务、行锁、唯一键、崩溃恢复等任何数据库语义；</li>
 *   <li>唯一用途：让登录/升级流程的逻辑分支可被自动化验证。
 *       唯一键、隔离级别等语义<b>只有</b> {@code JdbcUserRepository} 的真实数据库测试
 *       （BLOCKED，见持久化测试报告）才能验证。</li>
 * </ul>
 */
public class InMemoryUserRepository implements UserRepository {

    private long sequence = 0;

    private final Map<Long, User> byId = new LinkedHashMap<>();

    private final Map<String, String> passwordHashByEmail = new LinkedHashMap<>();

    @Override
    public Optional<User> findById(long id) {
        if (id <= 0) {
            throw new IllegalArgumentException("id 必须为正整数");
        }
        return Optional.ofNullable(byId.get(id));
    }

    @Override
    public Optional<User> findByEmail(String normalizedEmail) {
        requireNormalized(normalizedEmail);
        return byId.values().stream()
                .filter(u -> u.email().equals(normalizedEmail))
                .findFirst();
    }

    @Override
    public Optional<String> findPasswordHashByEmail(String normalizedEmail) {
        requireNormalized(normalizedEmail);
        return Optional.ofNullable(passwordHashByEmail.get(normalizedEmail));
    }

    @Override
    public User insert(String normalizedEmail, String displayName, String passwordHash) {
        requireNormalized(normalizedEmail);
        Objects.requireNonNull(passwordHash, "passwordHash 不能为 null");
        Objects.requireNonNull(displayName, "displayName 不能为 null");
        boolean emailTaken = passwordHashByEmail.containsKey(normalizedEmail)
                || findByEmail(normalizedEmail).isPresent();
        if (emailTaken) {
            // 模拟 uk_users_email 的唯一约束：与 JDBC 实现抛同一类型（org.springframework.dao），
            // 使服务层的唯一键冲突处理只有一条代码路径（无并发保证，数据库级语义属 BLOCKED 集成测试）
            throw new org.springframework.dao.DuplicateKeyException("邮箱已存在：" + normalizedEmail);
        }
        long id = ++sequence;
        User user = new User(id, normalizedEmail, displayName, UserStatus.ACTIVE, Instant.now(), null);
        byId.put(id, user);
        passwordHashByEmail.put(normalizedEmail, passwordHash);
        return user;
    }

    @Override
    public boolean updateDisplayName(long id, String displayName) {
        Objects.requireNonNull(displayName, "displayName 不能为 null");
        return mutate(id, u -> new User(u.id(), u.email(), displayName, u.status(), u.createdAt(), u.deletedAt()));
    }

    @Override
    public boolean updatePasswordHash(long id, String newPasswordHash) {
        Objects.requireNonNull(newPasswordHash, "newPasswordHash 不能为 null");
        User user = byId.get(id);
        if (user == null) {
            return false;
        }
        passwordHashByEmail.put(user.email(), newPasswordHash);
        return true;
    }

    /** 测试辅助：直接放置用户与哈希（模拟既有数据）。 */
    public void seed(User user, String passwordHash) {
        byId.put(user.id(), user);
        passwordHashByEmail.put(user.email(), passwordHash);
    }

    public int size() {
        return byId.size();
    }

    private boolean mutate(long id, java.util.function.UnaryOperator<User> operator) {
        User current = byId.get(id);
        if (current == null) {
            return false;
        }
        byId.put(id, operator.apply(current));
        return true;
    }

    private static void requireNormalized(String normalizedEmail) {
        Objects.requireNonNull(normalizedEmail, "normalizedEmail 不能为 null");
        if (normalizedEmail.isBlank()) {
            throw new IllegalArgumentException("normalizedEmail 不能为空白");
        }
    }
}
