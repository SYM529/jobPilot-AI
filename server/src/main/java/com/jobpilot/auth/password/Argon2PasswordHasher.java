package com.jobpilot.auth.password;

import java.util.Base64;
import java.util.Objects;

import org.springframework.security.crypto.argon2.Argon2PasswordEncoder;

/**
 * Argon2id 实现（E.2-C2-a；算法由 E.2-B1 Q-B 裁决）。
 *
 * <p><b>参数</b>（写死为常量，<b>不按环境调整</b>——调低就是降级安全）：
 * <ul>
 *   <li>盐 16 字节，每个密码独立随机（由 {@link Argon2PasswordEncoder} 内部用 {@code SecureRandom} 生成）</li>
 *   <li>哈希输出 32 字节</li>
 *   <li>并行度 {@code p=1}、内存 {@code m=19456} KiB（19 MiB）、迭代 {@code t=2}</li>
 *   <li>版本 {@code v=19}（0x13），编码串自带参数，因此旧参数永远可验证</li>
 * </ul>
 *
 * <p><b>为什么不直接用 {@code defaultsForSpringSecurity_v5_8()}</b>：那个工厂方法的参数属于
 * Spring Security 自己的策略，会随库版本变化。密码参数是<b>我们</b>的安全契约，必须写死在这里，
 * 否则升级依赖会悄悄改变哈希强度。
 *
 * <p><b>算法降级防护</b>：{@link #verify} 先检查编码串前缀是否为 {@code $argon2id$}。
 * 这一步挡住"库里某行被换成 bcrypt/hash 明文/SHA-256 摘要"时被当作合法凭据验证。
 */
public final class Argon2PasswordHasher implements PasswordHasher {

    /** 编码串的算法标识前缀；用于拒绝非 argon2id 的存储值。 */
    static final String ENCODED_PREFIX = "$argon2id$";

    private static final int SALT_LENGTH = 16;

    private static final int HASH_LENGTH = 32;

    private static final int PARALLELISM = 1;

    private static final int MEMORY_KIB = 19_456;

    private static final int ITERATIONS = 2;

    /** 结构预检的 hash 最小字节数：低于此值 BC 会抛 IllegalStateException（E.2-C2-c 实测）。 */
    private static final int MIN_HASH_BYTES = 4;

    private final Argon2PasswordEncoder encoder;

    public Argon2PasswordHasher() {
        this(new Argon2PasswordEncoder(
                SALT_LENGTH, HASH_LENGTH, PARALLELISM, MEMORY_KIB, ITERATIONS));
    }

    /** 供测试注入自定义参数的编码器（例如模拟"旧参数"以验证 {@link #needsUpgrade}）。 */
    Argon2PasswordHasher(Argon2PasswordEncoder encoder) {
        this.encoder = Objects.requireNonNull(encoder, "encoder 不能为 null");
    }

    @Override
    public String hash(CharSequence rawPassword) {
        if (rawPassword == null) {
            throw new IllegalArgumentException("密码不能为 null");
        }
        int length = rawPassword.length();
        if (length < MIN_LENGTH || length > MAX_LENGTH) {
            // 刻意不回显密码内容，也不回显实际长度之外的任何信息
            throw new IllegalArgumentException(
                    "密码长度必须在 " + MIN_LENGTH + "~" + MAX_LENGTH + " 个字符之间");
        }
        return encoder.encode(rawPassword);
    }

    @Override
    public boolean verify(CharSequence rawPassword, String encodedHash) {
        if (rawPassword == null || encodedHash == null) {
            return false;
        }
        if (!isDecodable(encodedHash)) {
            // 解析类失败（格式错误 / 段数不足 / 参数非法 / 编码截断）在此拦截，
            // 一律返回 false：坏行是数据问题，不能让登录 500，也不能进 BC 掩盖成别的异常。
            return false;
        }
        try {
            return encoder.matches(rawPassword, encodedHash);
        } catch (IllegalArgumentException | IndexOutOfBoundsException ex) {
            // 结构预检通过后仍出现的解析类异常（防御性兜底，例如版本号非 0x13 等编码器侧校验）：
            // 仍属"坏行"，返回 false。
            return false;
        }
        // 刻意不捕获 IllegalStateException 与其它运行时异常：
        // 结构合法却仍然失败，意味着是编码器内部状态 / 环境问题（而非坏数据），
        // 必须向上抛出保持可诊断（提示词 C2 第 3 条），绝不伪装成"密码错误"。
        // Error 一律不捕获。
    }

    @Override
    public boolean needsUpgrade(String encodedHash) {
        if (encodedHash == null || !isDecodable(encodedHash)) {
            return false;
        }
        try {
            return encoder.upgradeEncoding(encodedHash);
        } catch (IllegalArgumentException | IndexOutOfBoundsException ex) {
            // 与 verify 同理：编码器侧解析类校验失败 ⇒ 无法判断"是否更弱"，不动它
            return false;
        }
        // IllegalStateException 及其它运行时异常：同 verify，不吞（可诊断优先）
    }

    /**
     * 编码串结构预检（E.2-C2-c1 C2）：在进入 BouncyCastle 之前把<b>解析类失败</b>拦下，
     * 使「坏数据返回 false」与「内部错误向上抛」可以被<b>安全区分</b>——
     * 这是提示词 C2 第 2/3 条（不吞所有 RuntimeException、内部异常可诊断）的成立前提。
     *
     * <p>检查项与三种已实测异常形态的对应：
     * <ol>
     *   <li>前缀必须为 {@code $argon2id$}（拒绝算法降级，如 {@code $bcrypt$} / {@code $argon2i$}）；</li>
     *   <li>{@code split('$')} 恰好 6 段（空 + argon2id + v=… + m,t,p + salt + hash）
     *       —— 拦截「段数不足 → ArrayIndexOutOfBoundsException」（E.2-C2-a）；</li>
     *   <li>参数段 {@code m=数字,t=数字,p=数字}（数字超 int 范围亦在此拦截）；</li>
     *   <li>salt / hash 段必须是可解码的 base64url，且 hash 解码后 ≥ 4 字节
     *       —— 拦截「hash 截断 → BC {@code IllegalStateException("output length less than 4")}」（E.2-C2-c）；</li>
     *   <li>base64 非法 → IllegalArgumentException 在此拦截（不再依赖 BC 的异常形态）。</li>
     * </ol>
     *
     * <p>预检通过后 BC 仍抛出的异常<b>不再被吞</b>——那是真正的内部/环境错误。
     *
     * @return {@code true} 表示结构可交给编码器；{@code false} 表示坏行（verify 返回 false）
     */
    static boolean isDecodable(String encodedHash) {
        if (!encodedHash.startsWith(ENCODED_PREFIX)) {
            return false;
        }
        String[] parts = encodedHash.split("\\$");
        if (parts.length != 6 || !"argon2id".equals(parts[1])) {
            return false;
        }
        if (!parts[2].startsWith("v=")) {
            return false;
        }
        String[] params = parts[3].split(",");
        if (params.length != 3) {
            return false;
        }
        for (String param : params) {
            int eq = param.indexOf('=');
            if (eq <= 0) {
                return false;
            }
            try {
                Integer.parseInt(param.substring(eq + 1));
            } catch (NumberFormatException ex) {
                return false;
            }
        }
        try {
            decodeLoose(parts[4]);
            byte[] hash = decodeLoose(parts[5]);
            if (hash.length < MIN_HASH_BYTES) {
                return false;
            }
        } catch (IllegalArgumentException ex) {
            return false;
        }
        return true;
    }

    /**
     * 兼容两种 base64 字母表的宽松解码：Spring Security 的 Argon2 编码串对 salt/hash
     * 使用<b>标准</b> Base64（可含 {@code +}/{@code /}），而 JOSE 生态惯用 base64url。
     * 两种都无法解码才视为非法（异常沿调用点收敛为"坏行"）。
     */
    private static byte[] decodeLoose(String value) {
        try {
            return Base64.getDecoder().decode(value);
        } catch (IllegalArgumentException standardFailure) {
            return Base64.getUrlDecoder().decode(value);
        }
    }
}
