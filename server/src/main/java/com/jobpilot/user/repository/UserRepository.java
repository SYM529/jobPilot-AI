package com.jobpilot.user.repository;

import java.util.Optional;

import com.jobpilot.user.domain.User;

/**
 * 用户数据访问边界（E.2-B4 定义，E.2-C2-b 扩展为持久化契约）。
 *
 * <p><b>边界约束</b>：
 * <ul>
 *   <li>只暴露"按主键/按唯一键"的点查，不暴露"全表扫描"——避免上游写出无过滤条件的查询；</li>
 *   <li>不做业务判断（状态、权限、租户），只负责存取；</li>
 *   <li>实现类<b>必须</b>是真实持久化实现（JDBC）；内存替身只允许出现在测试源码。</li>
 * </ul>
 *
 * <p><b>E.2-C2-b 扩展说明（相对 E.2-B4）</b>：本提示词明确要求「按规范化邮箱查询用户」，
 * 因此 {@link #findByEmail} 在本阶段进入接口。旧 Javadoc 中「Q-04 裁决前不提供该方法」的
 * 保留条款由 {@code com.jobpilot.user.domain.Emails} 的规范化规则接替：
 * <b>存储与查询统一使用规范化（trim + 小写）后的值</b>，不再依赖库排序规则的大小写行为。
 *
 * <p><b>密码材料边界</b>：{@link #findPasswordHashByEmail} 与 {@link #insert} 是
 * {@code password_hash} 唯一的出入通道。哈希<b>不得</b>进入 {@link User} 领域对象——
 * 一旦进入就会顺着 {@code toString()}、日志、异常消息扩散。哈希只流经
 * 仓储 ↔ {@code PasswordHasher}。
 */
public interface UserRepository {

    /**
     * 按主键查询用户。
     *
     * @param id 用户主键
     * @return 用户；不存在时为 {@link Optional#empty()}
     */
    Optional<User> findById(long id);

    /**
     * 按规范化邮箱查询用户。
     *
     * @param normalizedEmail <b>必须已经</b> {@code Emails.normalize} 规范化
     *        （trim + 小写）。实现<b>不</b>再次归一，避免两套规范化规则并存。
     * @return 用户；不存在时为 {@link Optional#empty()}
     */
    Optional<User> findByEmail(String normalizedEmail);

    /**
     * 按规范化邮箱查询存储的密码哈希（登录验证专用，不走 {@link User} 领域对象）。
     *
     * @param normalizedEmail 必须已规范化
     * @return Argon2id 自描述编码串；用户不存在时为 {@link Optional#empty()}
     */
    Optional<String> findPasswordHashByEmail(String normalizedEmail);

    /**
     * 创建用户（注册）。
     *
     * <p>{@code status} 固定为 {@code active}（无邮箱验证流程，ADR-004 非目标）；
     * {@code created_at} 由数据库时钟写入（服务器 UTC，G-T5）。
     *
     * @param normalizedEmail 必须已规范化；唯一键冲突时抛出数据访问异常（映射 409 属服务层职责）
     * @param displayName     展示名（领域校验规则同 {@link User}）
     * @param passwordHash    Argon2id 自描述编码串；不得为 {@code null}
     * @return 创建后的用户（含生成的 id 与数据库写入的 created_at）
     */
    User insert(String normalizedEmail, String displayName, String passwordHash);

    /**
     * 更新展示名（「允许更新的用户字段」之一；{@code email} 不在本阶段允许更新）。
     *
     * @param id          用户主键
     * @param displayName 新展示名
     * @return 是否确实更新了 1 行（用户不存在时为 {@code false}）
     */
    boolean updateDisplayName(long id, String displayName);

    /**
     * 更新密码哈希（登录时的无感参数升级；改密流程复用同一入口）。
     *
     * @param id           用户主键
     * @param newPasswordHash 新的 Argon2id 编码串
     * @return 是否确实更新了 1 行
     */
    boolean updatePasswordHash(long id, String newPasswordHash);
}
