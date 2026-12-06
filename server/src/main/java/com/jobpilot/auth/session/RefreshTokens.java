package com.jobpilot.auth.session;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.util.Base64;
import java.util.Objects;

/**
 * refresh token 生成与摘要（E.2-C2-b，逐条遵循 ADR-002 §2）。
 *
 * <ul>
 *   <li><b>本体</b>：32 字节 CSPRNG（{@link SecureRandom}）→ base64url 无 padding = <b>43 字符</b>；</li>
 *   <li><b>存储</b>：数据库只保存 {@code SHA-256 hex}（64 字符，{@code CHAR(64) ascii_bin}），
 *       <b>明文令牌不落库、不落日志</b>；</li>
 *   <li><b>不得把本 SHA-256 方案用于密码</b>：密码是低熵输入，必须走 Argon2id
 *       （{@code PasswordHasher}）；本类只处理 32 字节高熵随机值，与 ADR-002 的分工一致。</li>
 * </ul>
 */
public final class RefreshTokens {

    /** ADR-002 §2：令牌本体为 32 字节 CSPRNG。 */
    public static final int TOKEN_BYTES = 32;

    /** base64url(32B) 无 padding 的固定长度，用于形态校验。 */
    public static final int TOKEN_LENGTH = 43;

    /** SHA-256 hex 的固定长度（{@code refresh_token_hash CHAR(64)}）。 */
    public static final int HASH_LENGTH = 64;

    private static final SecureRandom RANDOM = new SecureRandom();

    private RefreshTokens() {
    }

    /**
     * 生成新的 refresh token 明文。
     *
     * <p><b>生命周期约束</b>：返回值只允许在内存中传给 HTTP 层（写 cookie）与
     * {@link RefreshTokens#sha256Hex}；<b>不得</b>写入日志、异常消息或 {@code toString()}。
     *
     * @return 43 字符的 base64url 随机串
     */
    public static String generate() {
        byte[] bytes = new byte[TOKEN_BYTES];
        RANDOM.nextBytes(bytes);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
    }

    /**
     * 计算令牌的 SHA-256 hex 摘要（入库值）。
     *
     * @param token 明文令牌；不得为 {@code null}
     * @return 64 字符小写 hex
     */
    public static String sha256Hex(String token) {
        Objects.requireNonNull(token, "token 不能为 null");
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256")
                    .digest(token.getBytes(StandardCharsets.US_ASCII));
            StringBuilder hex = new StringBuilder(HASH_LENGTH);
            for (byte b : digest) {
                hex.append(Character.forDigit((b >> 4) & 0xF, 16))
                        .append(Character.forDigit(b & 0xF, 16));
            }
            return hex.toString();
        } catch (NoSuchAlgorithmException ex) {
            // JRE 必带 SHA-256；缺失属于运行环境损坏，直接失败而非降级
            throw new IllegalStateException("SHA-256 不可用", ex);
        }
    }
}
