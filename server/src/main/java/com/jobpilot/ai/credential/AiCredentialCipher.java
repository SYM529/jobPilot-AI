package com.jobpilot.ai.credential;

import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.SecureRandom;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.regex.Pattern;

import javax.crypto.Cipher;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;

/**
 * 用户模型密钥的 AES-256-GCM 加解密（E.24-A §4）。
 *
 * <p>结构与 {@code com.jobpilot.auth.session.RefreshTokenCipher} 同构：
 * KID 多密钥、12 字节随机 IV、128 位 tag、按行内 KID 精确选键。
 * 之所以<b>不共用</b>同一个类：两者 AAD 语义与表不同，混用会让"refresh 密文"与
 * "模型密钥密文"在概念上可互换，属于不必要的耦合。
 *
 * <p><b>AAD = {@code userId|provider|keyVersion}</b>：把密文绑定到"哪个用户的哪个供应商"，
 * 即便数据库被改写成别人的行，AEAD 校验也会失败。
 *
 * <p><b>fail-closed</b>：未知 KID、tag 校验失败、AAD 不匹配一律抛
 * {@link IllegalStateException}（对外 50001），绝不降级返回空串或平台密钥。
 *
 * <p>任何异常消息都<b>不</b>包含密文、明文或密钥片段。
 */
public final class AiCredentialCipher {

    private static final int KEY_BYTES = 32;

    private static final int IV_BYTES = 12;

    private static final int TAG_BITS = 128;

    private static final String TRANSFORMATION = "AES/GCM/NoPadding";

    private static final Pattern KID_PATTERN = Pattern.compile("^[A-Za-z0-9_-]{1,32}$");

    private static final SecureRandom RANDOM = new SecureRandom();

    private final String activeKid;

    private final Map<String, SecretKeySpec> keys;

    private AiCredentialCipher(String activeKid, Map<String, SecretKeySpec> keys) {
        this.activeKid = activeKid;
        this.keys = Map.copyOf(keys);
    }

    /**
     * 从 KID 与密钥规格构造；任一键非法、重复或 activeKid 不在表中即抛
     * {@link IllegalArgumentException}（配置错误，启动失败）。
     */
    public static AiCredentialCipher fromSpec(String activeKid, String spec) {
        if (activeKid == null || activeKid.isBlank() || !KID_PATTERN.matcher(activeKid).matches()) {
            throw new IllegalArgumentException("APP_AI_CRED_KEK_ACTIVE_KID 非法");
        }
        if (spec == null || spec.isBlank()) {
            throw new IllegalArgumentException("APP_AI_CRED_KEK_KEYS 未配置");
        }
        Map<String, SecretKeySpec> parsed = new LinkedHashMap<>();
        for (String part : spec.split(",")) {
            String entry = part.trim();
            if (entry.isEmpty()) {
                continue;
            }
            int colon = entry.indexOf(':');
            if (colon <= 0 || colon == entry.length() - 1) {
                throw new IllegalArgumentException("APP_AI_CRED_KEK_KEYS 条目格式非法（应为 kid:base64）");
            }
            String kid = entry.substring(0, colon).trim();
            if (!KID_PATTERN.matcher(kid).matches()) {
                throw new IllegalArgumentException("APP_AI_CRED_KEK_KEYS 含非法 kid");
            }
            if (parsed.containsKey(kid)) {
                throw new IllegalArgumentException("APP_AI_CRED_KEK_KEYS 含重复 kid");
            }
            byte[] raw;
            try {
                raw = Base64.getDecoder().decode(entry.substring(colon + 1).trim());
            } catch (IllegalArgumentException ex) {
                throw new IllegalArgumentException(
                        "APP_AI_CRED_KEK_KEYS 的 base64 非法（kid=" + kid + "）");
            }
            if (raw.length != KEY_BYTES) {
                throw new IllegalArgumentException(
                        "APP_AI_CRED_KEK_KEYS 的密钥必须为 32 字节（kid=" + kid + "）");
            }
            parsed.put(kid, new SecretKeySpec(raw, "AES"));
        }
        if (!parsed.containsKey(activeKid)) {
            throw new IllegalArgumentException("APP_AI_CRED_KEK_ACTIVE_KID 不在密钥表中");
        }
        return new AiCredentialCipher(activeKid, parsed);
    }

    public String activeKid() {
        return activeKid;
    }

    /** 用 active KID 加密。 */
    public EncryptedSecret encrypt(String plaintext, long userId, String provider) {
        Objects.requireNonNull(plaintext, "plaintext 不能为 null");
        byte[] iv = new byte[IV_BYTES];
        RANDOM.nextBytes(iv);
        try {
            Cipher cipher = Cipher.getInstance(TRANSFORMATION);
            cipher.init(Cipher.ENCRYPT_MODE, keys.get(activeKid), new GCMParameterSpec(TAG_BITS, iv));
            cipher.updateAAD(aad(userId, provider, activeKid));
            byte[] ciphertext = cipher.doFinal(plaintext.getBytes(StandardCharsets.UTF_8));
            return new EncryptedSecret(iv, ciphertext, activeKid);
        } catch (GeneralSecurityException ex) {
            throw new IllegalStateException("ai credential encrypt failed", ex);
        }
    }

    /**
     * 按行内 KID 解密。
     *
     * @throws IllegalStateException 未知 KID 或 AEAD 校验失败（fail-closed）
     */
    public String decrypt(byte[] iv, byte[] ciphertext, String keyVersion, long userId, String provider) {
        SecretKeySpec key = keys.get(keyVersion);
        if (key == null || iv == null || iv.length != IV_BYTES || ciphertext == null) {
            throw new IllegalStateException("ai credential decrypt failed");
        }
        try {
            Cipher cipher = Cipher.getInstance(TRANSFORMATION);
            cipher.init(Cipher.DECRYPT_MODE, key, new GCMParameterSpec(TAG_BITS, iv));
            cipher.updateAAD(aad(userId, provider, keyVersion));
            return new String(cipher.doFinal(ciphertext), StandardCharsets.UTF_8);
        } catch (GeneralSecurityException ex) {
            throw new IllegalStateException("ai credential decrypt failed");
        }
    }

    private static byte[] aad(long userId, String provider, String keyVersion) {
        String value = userId + "|" + provider + "|" + keyVersion;
        return value.getBytes(StandardCharsets.UTF_8);
    }

    /** 加密结果；{@code toString} 不泄露任何密钥材料。 */
    public record EncryptedSecret(byte[] iv, byte[] ciphertext, String keyVersion) {

        public EncryptedSecret {
            Objects.requireNonNull(iv, "iv 不能为 null");
            Objects.requireNonNull(ciphertext, "ciphertext 不能为 null");
            Objects.requireNonNull(keyVersion, "keyVersion 不能为 null");
        }

        @Override
        public String toString() {
            return "EncryptedSecret{keyVersion=" + keyVersion + ", ciphertext=<withheld>}";
        }
    }
}
