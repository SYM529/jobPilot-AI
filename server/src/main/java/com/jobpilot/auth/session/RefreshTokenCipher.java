package com.jobpilot.auth.session;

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
 * 后继 refresh token 的 AES-256-GCM 暂存加解密（R3b §5）。
 *
 * <p>密钥来自环境变量（经 {@code AuthProperties.Rotation}），<b>不入库、不入仓、不入日志</b>。
 * 密文与 IV 随 journal 行落库；解密时按行内 {@code key_version}（KID）精确选键。
 *
 * <p><b>fail-closed</b>：未知 KID、tag 校验失败、AAD 不匹配一律抛
 * {@link IllegalStateException}（对外 500），绝不降级为 401/409，也绝不返回明文猜测。
 *
 * <p>AAD = {@code userId|familyId|oldTokenHash|rotationKeyHash|keyVersion}，
 * 防止把一条记录的密文搬到另一条记录。
 */
public final class RefreshTokenCipher {

    /** AES-256。 */
    private static final int KEY_BYTES = 32;

    /** GCM 推荐 nonce 长度。 */
    private static final int IV_BYTES = 12;

    /** GCM tag 128 bit。 */
    private static final int TAG_BITS = 128;

    private static final String TRANSFORMATION = "AES/GCM/NoPadding";

    private static final Pattern KID_PATTERN = Pattern.compile("^[A-Za-z0-9_-]{1,32}$");

    private static final SecureRandom RANDOM = new SecureRandom();

    private final String activeKid;

    private final Map<String, SecretKeySpec> keys;

    private RefreshTokenCipher(String activeKid, Map<String, SecretKeySpec> keys) {
        this.activeKid = activeKid;
        this.keys = Map.copyOf(keys);
    }

    /**
     * 从 {@code activeKid} 与 {@code "kid:base64,kid2:base64"} 规格构造。
     *
     * @throws IllegalArgumentException 任一键非法、kid 重复或 activeKid 不存在
     */
    public static RefreshTokenCipher fromSpec(String activeKid, String spec) {
        if (activeKid == null || activeKid.isBlank() || !KID_PATTERN.matcher(activeKid).matches()) {
            throw new IllegalArgumentException("APP_AUTH_ROTATION_ACTIVE_KID 非法");
        }
        if (spec == null || spec.isBlank()) {
            throw new IllegalArgumentException("APP_AUTH_ROTATION_KEYS 未配置");
        }
        Map<String, SecretKeySpec> parsed = new LinkedHashMap<>();
        for (String part : spec.split(",")) {
            String entry = part.trim();
            if (entry.isEmpty()) {
                continue;
            }
            int colon = entry.indexOf(':');
            if (colon <= 0 || colon == entry.length() - 1) {
                throw new IllegalArgumentException("APP_AUTH_ROTATION_KEYS 条目格式非法（应为 kid:base64）");
            }
            String kid = entry.substring(0, colon).trim();
            if (!KID_PATTERN.matcher(kid).matches()) {
                throw new IllegalArgumentException("APP_AUTH_ROTATION_KEYS 含非法 kid");
            }
            if (parsed.containsKey(kid)) {
                throw new IllegalArgumentException("APP_AUTH_ROTATION_KEYS 含重复 kid");
            }
            byte[] raw;
            try {
                raw = Base64.getDecoder().decode(entry.substring(colon + 1).trim());
            } catch (IllegalArgumentException ex) {
                throw new IllegalArgumentException("APP_AUTH_ROTATION_KEYS 的 base64 非法（kid=" + kid + "）");
            }
            if (raw.length != KEY_BYTES) {
                throw new IllegalArgumentException(
                        "APP_AUTH_ROTATION_KEYS 的密钥必须为 32 字节（kid=" + kid + "）");
            }
            parsed.put(kid, new SecretKeySpec(raw, "AES"));
        }
        if (!parsed.containsKey(activeKid)) {
            throw new IllegalArgumentException("APP_AUTH_ROTATION_ACTIVE_KID 不在密钥表中");
        }
        return new RefreshTokenCipher(activeKid, parsed);
    }

    public String activeKid() {
        return activeKid;
    }

    /** 用 active KID 加密后继明文。 */
    public EncryptedSuccessor encrypt(
            String plaintext, long userId, String familyId,
            String oldTokenHash, String rotationKeyHash) {
        Objects.requireNonNull(plaintext, "plaintext 不能为 null");
        byte[] iv = new byte[IV_BYTES];
        RANDOM.nextBytes(iv);
        try {
            Cipher cipher = Cipher.getInstance(TRANSFORMATION);
            cipher.init(Cipher.ENCRYPT_MODE,
                    keys.get(activeKid), new GCMParameterSpec(TAG_BITS, iv));
            cipher.updateAAD(aad(userId, familyId, oldTokenHash, rotationKeyHash, activeKid));
            byte[] ct = cipher.doFinal(plaintext.getBytes(StandardCharsets.US_ASCII));
            return new EncryptedSuccessor(iv, ct, activeKid);
        } catch (GeneralSecurityException ex) {
            // 加密失败属运行环境异常；不输出任何密钥/明文
            throw new IllegalStateException("rotation journal encrypt failed", ex);
        }
    }

    /**
     * 按行内 KID 解密后继明文。
     *
     * @throws IllegalStateException 未知 KID 或 AEAD 校验失败（500 fail closed）
     */
    public String decrypt(
            byte[] iv, byte[] ciphertext, String keyVersion,
            long userId, String familyId, String oldTokenHash, String rotationKeyHash) {
        SecretKeySpec key = keys.get(keyVersion);
        if (key == null) {
            throw new IllegalStateException("rotation journal decrypt failed: unknown kid");
        }
        if (iv == null || iv.length != IV_BYTES || ciphertext == null) {
            throw new IllegalStateException("rotation journal decrypt failed");
        }
        try {
            Cipher cipher = Cipher.getInstance(TRANSFORMATION);
            cipher.init(Cipher.DECRYPT_MODE, key, new GCMParameterSpec(TAG_BITS, iv));
            cipher.updateAAD(aad(userId, familyId, oldTokenHash, rotationKeyHash, keyVersion));
            byte[] plain = cipher.doFinal(ciphertext);
            return new String(plain, StandardCharsets.US_ASCII);
        } catch (GeneralSecurityException ex) {
            // AEADBadTagException / 非法 IV 等一律 fail closed，消息不带密文
            throw new IllegalStateException("rotation journal decrypt failed");
        }
    }

    private static byte[] aad(
            long userId, String familyId, String oldTokenHash, String rotationKeyHash, String keyVersion) {
        String value = userId + "|" + familyId + "|" + oldTokenHash + "|" + rotationKeyHash + "|" + keyVersion;
        return value.getBytes(StandardCharsets.UTF_8);
    }

    /** 加密结果：IV + 密文（含 tag）+ KID。 */
    public record EncryptedSuccessor(byte[] iv, byte[] ciphertext, String keyVersion) {

        public EncryptedSuccessor {
            Objects.requireNonNull(iv, "iv 不能为 null");
            Objects.requireNonNull(ciphertext, "ciphertext 不能为 null");
            Objects.requireNonNull(keyVersion, "keyVersion 不能为 null");
        }

        @Override
        public String toString() {
            return "EncryptedSuccessor{keyVersion=" + keyVersion + ", ciphertext=<withheld>}";
        }
    }
}
