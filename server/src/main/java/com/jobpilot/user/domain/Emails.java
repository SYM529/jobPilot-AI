package com.jobpilot.user.domain;

import java.util.Locale;
import java.util.Objects;

/**
 * 邮箱规范化（E.2-C2-b）。
 *
 * <p><b>规则来源</b>：E.2-C2-b 提示词明确要求「按规范化邮箱查询用户」，这是对
 * {@code UserRepository} 旧 Javadoc 中「Q-04 裁决前不提供 {@code findByEmail}」约束的
 * 推进授权：<b>规范化 = trim + 全小写</b>（{@link Locale#ROOT}，避免土耳其语 i 等区域陷阱）。
 *
 * <p><b>为什么选择小写归一而不是依赖库排序规则</b>：{@code utf8mb4_0900_ai_ci} 是
 * 大小写<b>不敏感</b>排序（Q-04 记录的既有风险），若写入原样大小写、查询用另一个大小写，
 * 「唯一」与「判重」的行为取决于库的排序规则细节，跨环境不可复现。
 * 由应用层统一归一后<b>存储与查询使用同一值</b>，唯一约束语义即为确定行为。
 * 展示层若需要原始大小写，应在注册时另行保存（本阶段不引入，避免与冻结字段清单冲突）。
 *
 * <p><b>不做的事</b>：不做 RFC 5322 全量解析；不做域名部分 vs 本地部分的差异化处理
 * （本地部分按 RFC 5321 理论上是大小写敏感的，但工程实践与主流服务商均按不敏感处理，
 * 与 {@code User.EMAIL_PATTERN} 的拦截边界一致）。
 */
public final class Emails {

    private Emails() {
    }

    /**
     * 规范化后的邮箱形态校验（E.2-C4）：与 {@code User} 领域的拦截边界一致——
     * 只拦截明显非法输入，不做 RFC 5322 全量解析。
     *
     * <p><b>调用时机</b>：必须在 {@link #normalize} 之后（DTO 的 Bean Validation 发生在
     * 规范化之前，无法校验"trim 后的值"；注册入口因此把格式校验后置到服务层）。
     *
     * @param normalizedEmail 已规范化的邮箱
     * @return 是否符合形态
     */
    public static boolean isWellFormed(String normalizedEmail) {
        return normalizedEmail != null && EMAIL_SHAPE.matcher(normalizedEmail).matches();
    }

    /** 与 {@code User.EMAIL_PATTERN} 同一形态边界（保持一处语义，两处使用）。 */
    private static final java.util.regex.Pattern EMAIL_SHAPE =
            java.util.regex.Pattern.compile("^[A-Za-z0-9._%+\\-]+@[A-Za-z0-9.\\-]+\\.[A-Za-z]{2,}$");

    /**
     * 规范化邮箱：{@code trim} + 全小写。
     *
     * @param raw 原始输入；不得为 {@code null}
     * @return 规范化后的邮箱；空白输入抛异常
     * @throws NullPointerException 输入为 {@code null}
     * @throws IllegalArgumentException 输入为空白
     */
    public static String normalize(String raw) {
        Objects.requireNonNull(raw, "email 不能为 null");
        String normalized = raw.trim().toLowerCase(Locale.ROOT);
        if (normalized.isEmpty()) {
            throw new IllegalArgumentException("email 不能为空白");
        }
        return normalized;
    }
}
