package com.jobpilot.auth.password;

/**
 * 密码哈希边界（E.2-C2-a，替换原 {@code CredentialBoundary}）。
 *
 * <p><b>为什么换掉旧接口</b>：旧的 {@code boolean matches(CharSequence rawSecret)} 只有"比对"一个动作，
 * 而 Argon2 的验证必须拿到<b>库里那段自描述编码串</b>（里面有算法、版本、参数、盐）。
 * 旧签名无从表达这一点，因此不是"重命名"，是签名本身不成立。
 *
 * <p><b>三个方法的边界</b>：
 * <ul>
 *   <li>{@link #hash} —— 只在注册/改密时调用一次。受策略约束（见下方常量）。</li>
 *   <li>{@link #verify} —— 登录时调用。<b>对损坏/陌生的编码一律返回 {@code false}</b>，
 *       不抛异常：一个坏掉的行不该让整个登录流程 500。</li>
 *   <li>{@link #needsUpgrade} —— 登录成功后调用。参数低于当前策略时返回 {@code true}，
 *       调用方应当<b>立即用新参数重算并写回</b>（用户无感）。</li>
 * </ul>
 *
 * <p><b>密码策略</b>（默认值，未经人工裁决，可在实现阶段调整）：长度 12~128 字符，不强制字符类组合。
 * <ul>
 *   <li>下限 12：长度比复杂度更有效（NIST SP 800-63B 方向）；</li>
 *   <li>上限 128：Argon2 的成本随输入长度增长，无限长输入是 DoS 面；</li>
 *   <li>不限制字符集：允许任意 Unicode，<b>不做 trim、不做归一化</b>——
 *       密码就是用户输入的那串字符，任何"替他整理"都会改变结果。</li>
 * </ul>
 *
 * <p><b>日志边界</b>：实现<b>不得</b>记录明文密码，也<b>不得</b>记录完整的哈希串。
 * 需要排查时只允许记录编码串的算法标识（如 {@code argon2id}）与参数。
 */
public interface PasswordHasher {

    /** 密码最小长度（字符数，按 Unicode 码点计数由实现决定）。 */
    int MIN_LENGTH = 12;

    /** 密码最大长度。 */
    int MAX_LENGTH = 128;

    /**
     * 生成自描述编码串。
     *
     * @param rawPassword 明文；不得为 {@code null}
     * @return 形如 {@code $argon2id$v=19$m=19456,t=2,p=1$<salt>$<hash>}
     * @throws IllegalArgumentException 密码为 {@code null} 或长度超出策略
     */
    String hash(CharSequence rawPassword);

    /**
     * 校验密码。
     *
     * @param rawPassword 明文；{@code null} 返回 {@code false}（不抛异常，避免登录接口 500）
     * @param encodedHash 库中存储的编码串；{@code null}/空白/格式损坏/算法不认识均返回 {@code false}
     * @return 是否匹配
     */
    boolean verify(CharSequence rawPassword, String encodedHash);

    /**
     * 判断存储的哈希是否需要按当前策略重算。
     *
     * @param encodedHash 库中存储的编码串
     * @return 需要升级返回 {@code true}；无法解析时返回 {@code false}（无法判断则不动它）
     */
    boolean needsUpgrade(String encodedHash);
}
