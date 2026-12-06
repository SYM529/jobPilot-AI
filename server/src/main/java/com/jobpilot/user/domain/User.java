package com.jobpilot.user.domain;

import java.time.Instant;
import java.util.Objects;
import java.util.regex.Pattern;

/**
 * 用户领域对象（E.2-B1 建立，E.2-B2 纳入 {@code status}）。
 *
 * <p><b>字段来源</b>：{@code docs/phase-d/phase-d-database-design.md} §2.1 列出
 * {@code password_hash, display_name, status, created_at, deleted_at}；
 * {@code id} 与 {@code UK(email)} 见 {@code phase-d-ddl-spec.md} §3.1。
 *
 * <p><b>{@code status} 的裁决</b>：规范原文只写了字段名、未给取值（Q-03），
 * 取值集由 E.2-B1 人工裁决确定为 {@code active} / {@code disabled}，见 {@link UserStatus}。
 * <b>删除态不进入 status</b>，由 {@link #deletedAt} 表达——否则会出现"status=deleted 但 deleted_at 为 null"
 * 这类双真相。
 *
 * <p><b>刻意未纳入的字段</b>：{@code password_hash}。Q-01 已裁决算法为 Argon2id（E.2-B1 Q-B），
 * 但密码材料<b>不得</b>进入领域模型——一旦进入，它就会顺着 {@code toString()}、日志、
 * 异常消息四处流动。密码只经由 {@code com.jobpilot.auth.password.PasswordHasher} 处理，
 * 领域对象对"凭据"一无所知。
 *
 * <p><b>候选约定</b>（规格标注【候选】，实现已采用但需人工确认）：
 * {@code email VARCHAR(254)}、{@code display_name VARCHAR(64)}。
 *
 * <p><b>不做的判断</b>：
 * <ul>
 *   <li>email 大小写敏感性属【待决】Q-04（库默认排序规则大小写不敏感），
 *       本模型<b>不</b>做任何大小写归一，只在持久化层之外保持原样；</li>
 *   <li><b>不定义任何状态转换方法</b>（如 {@code disable()}）——转换规则尚未裁决，
 *       擅自加方法等于凭空规定业务流程。</li>
 * </ul>
 *
 * @param id          主键（有符号 BIGINT：ADR-002 §2 明确禁止 UNSIGNED）
 * @param email       登录邮箱；唯一
 * @param displayName 展示名
 * @param status      账户状态；不允许 {@code null}（对应列 NOT NULL）
 * @param createdAt   创建时间（UTC）
 * @param deletedAt   软删除时间（UTC）；{@code null} 表示未删除
 */
public record User(
        long id,
        String email,
        String displayName,
        UserStatus status,
        Instant createdAt,
        Instant deletedAt) {

    /** 邮箱最大长度：规格 §3.1【候选】254 = RFC 5321 上限。 */
    public static final int EMAIL_MAX_LENGTH = 254;

    /** 展示名最大长度：规格 §3.1【候选】64。 */
    public static final int DISPLAY_NAME_MAX_LENGTH = 64;

    /**
     * 邮箱格式：仅用于拦截明显非法输入。
     *
     * <p>不做 RFC 5322 全量解析——那需要完整语法库，且会把「合法但罕见」的地址拒掉；
     * 真正的投递可行性只能由发信验证，不在本模块范围。
     */
    private static final Pattern EMAIL_PATTERN =
            Pattern.compile("^[A-Za-z0-9._%+\\-]+@[A-Za-z0-9.\\-]+\\.[A-Za-z]{2,}$");

    public User {
        if (id <= 0) {
            throw new IllegalArgumentException("用户 id 必须为正整数");
        }
        String normalizedEmail = Objects.requireNonNull(email, "email 不能为 null").trim();
        if (normalizedEmail.isEmpty()) {
            throw new IllegalArgumentException("email 不能为空白");
        }
        if (normalizedEmail.length() > EMAIL_MAX_LENGTH) {
            throw new IllegalArgumentException("email 长度不得超过 " + EMAIL_MAX_LENGTH);
        }
        if (!EMAIL_PATTERN.matcher(normalizedEmail).matches()) {
            throw new IllegalArgumentException("email 格式不合法");
        }
        String normalizedName = Objects.requireNonNull(displayName, "displayName 不能为 null").trim();
        if (normalizedName.isEmpty()) {
            throw new IllegalArgumentException("displayName 不能为空白");
        }
        if (normalizedName.length() > DISPLAY_NAME_MAX_LENGTH) {
            throw new IllegalArgumentException(
                    "displayName 长度不得超过 " + DISPLAY_NAME_MAX_LENGTH);
        }
        Objects.requireNonNull(createdAt, "createdAt 不能为 null");
        Objects.requireNonNull(status, "status 不能为 null");
        email = normalizedEmail;
        displayName = normalizedName;
    }

    /** 是否已软删除。 */
    public boolean isDeleted() {
        return deletedAt != null;
    }
}
