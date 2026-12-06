package com.jobpilot.user.service;

import java.util.Objects;

import org.springframework.dao.DuplicateKeyException;

import com.jobpilot.common.api.ApiErrorCode;
import com.jobpilot.common.exception.BusinessException;
import com.jobpilot.user.domain.Emails;
import com.jobpilot.user.domain.User;
import com.jobpilot.user.repository.UserRepository;

/**
 * 用户注册服务（E.2-C4，端点契约 A-1：已明确且获批准）。
 *
 * <p><b>流程（顺序固定）</b>：
 * <ol>
 *   <li>{@code Emails.normalize} 统一规范化（Q-04 已批准：trim + 小写）——
 *       存储、判重、查询共用同一值；</li>
 *   <li>{@code PasswordHasher.hash}（Argon2id，策略 12~128 字符）——
 *       <b>明文密码只存在于本方法参数与哈希器的瞬时输入</b>，不进仓储、日志或响应；</li>
 *   <li>{@code UserRepository.insert}：初始状态固定 {@code active}（契约 A-1 示例；
 *       无邮箱验证流程），唯一键由数据库约束提供最终保障；</li>
 *   <li>唯一键冲突（{@link DuplicateKeyException}，含并发注册）⇒ 409 {@code 40902}，
 *       <b>不得 500、不得重复创建</b>。</li>
 * </ol>
 *
 * <p><b>不自动登录</b>（契约 A-1 明文）：注册不返回任何令牌、不创建会话——
 * 本服务<b>不依赖</b>会话/JWT 组件，结构上杜绝"注册即登录"。
 *
 * <p><b>响应边界</b>：返回 {@link User}（email/displayName/status/createdAt），
 * 不含 id 与任何密码材料；对外文案不含 SQL/数据库细节。
 */
public class UserRegistrationService {

    private final UserRepository userRepository;

    private final com.jobpilot.auth.password.PasswordHasher passwordHasher;

    public UserRegistrationService(
            UserRepository userRepository,
            com.jobpilot.auth.password.PasswordHasher passwordHasher) {
        this.userRepository = Objects.requireNonNull(userRepository, "userRepository 不能为 null");
        this.passwordHasher = Objects.requireNonNull(passwordHasher, "passwordHasher 不能为 null");
    }

    /**
     * 注册用户。
     *
     * @param rawEmail    原始邮箱（内部规范化）
     * @param rawPassword 原始密码（12~128 字符，DTO 与哈希器双重校验）
     * @param displayName 展示名（非空白，≤64）
     * @return 创建后的用户（初始 active；供响应组装，不含 id）
     * @throws BusinessException 409 {@code 40902}（邮箱已存在，含并发冲突）
     * @throws IllegalArgumentException 规范化/长度校验失败（DTO 层通常已拦截）
     */
    public User register(String rawEmail, String rawPassword, String displayName) {
        Objects.requireNonNull(rawPassword, "rawPassword 不能为 null");
        Objects.requireNonNull(displayName, "displayName 不能为 null");
        String email = Emails.normalize(rawEmail);

        // 格式校验必须在规范化之后（DTO 的 Bean Validation 校验的是原始输入）：
        // 带首尾空白的合法邮箱经 trim 后合法，直接放行；真正非法的形态 → 400 40001
        if (!Emails.isWellFormed(email)) {
            throw new BusinessException(
                    ApiErrorCode.INVALID_ARGUMENT, ApiErrorCode.INVALID_ARGUMENT.defaultMessage());
        }

        // Argon2id：独立盐、自描述编码串（≈97 字符 ≤ VARCHAR(255)）
        String passwordHash = passwordHasher.hash(rawPassword);

        try {
            return userRepository.insert(email, displayName, passwordHash);
        } catch (DuplicateKeyException ex) {
            // 并发注册与先后重复统一走 40902：数据库唯一键（uk_users_email）是最终保障，
            // 服务层只负责语义翻译；消息取错误码默认文案（与 HTTP 展示一致），不回显异常细节
            throw new BusinessException(
                    ApiErrorCode.EMAIL_ALREADY_EXISTS, ApiErrorCode.EMAIL_ALREADY_EXISTS.defaultMessage(), ex);
        }
    }
}
