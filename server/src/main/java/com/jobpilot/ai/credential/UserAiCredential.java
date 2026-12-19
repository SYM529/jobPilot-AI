package com.jobpilot.ai.credential;

import java.time.Instant;
import java.util.Arrays;

/**
 * 用户模型密钥记录（{@code user_ai_credentials} / V23）。
 *
 * <p>刻意<b>不</b>提供密文与 IV 的访问器：业务层永远只需要"掩码视图"与
 * "解密后的本次请求凭据"，没有任何合法用途需要把密文传出仓储层。
 * 密文字段由仓储在包内通过 {@link #withSecretAccess} 受控访问。
 *
 * <p>{@code toString} 只输出非敏感字段，便于误用日志时不泄密。
 */
public final class UserAiCredential {

    private final long id;
    private final long userId;
    private final String provider;
    private final String baseUrl;
    private final String model;
    private final byte[] keyCiphertext;
    private final byte[] keyIv;
    private final String keyVersion;
    private final String keyFingerprint;
    private final String keyHint;
    private final String status;
    private final Instant lastVerifiedAt;
    private final Instant createdAt;
    private final Instant updatedAt;

    public UserAiCredential(
            long id, long userId, String provider, String baseUrl, String model,
            byte[] keyCiphertext, byte[] keyIv, String keyVersion,
            String keyFingerprint, String keyHint, String status,
            Instant lastVerifiedAt, Instant createdAt, Instant updatedAt) {
        this.id = id;
        this.userId = userId;
        this.provider = provider;
        this.baseUrl = baseUrl;
        this.model = model;
        this.keyCiphertext = keyCiphertext;
        this.keyIv = keyIv;
        this.keyVersion = keyVersion;
        this.keyFingerprint = keyFingerprint;
        this.keyHint = keyHint;
        this.status = status;
        this.lastVerifiedAt = lastVerifiedAt;
        this.createdAt = createdAt;
        this.updatedAt = updatedAt;
    }

    public long id() {
        return id;
    }

    public long userId() {
        return userId;
    }

    public String provider() {
        return provider;
    }

    public String baseUrl() {
        return baseUrl;
    }

    public String model() {
        return model;
    }

    public String keyVersion() {
        return keyVersion;
    }

    public String keyFingerprint() {
        return keyFingerprint;
    }

    public String keyHint() {
        return keyHint;
    }

    public String status() {
        return status;
    }

    public Instant lastVerifiedAt() {
        return lastVerifiedAt;
    }

    public Instant createdAt() {
        return createdAt;
    }

    public Instant updatedAt() {
        return updatedAt;
    }

    /** 包内受控访问密文材料（仅供仓储与 {@link AiCredentialResolver}）。 */
    SecretMaterial withSecretAccess() {
        return new SecretMaterial(keyIv, keyCiphertext, keyVersion);
    }

    @Override
    public String toString() {
        return "UserAiCredential{id=" + id + ", userId=" + userId + ", provider=" + provider
                + ", model=" + model + ", status=" + status + ", keyVersion=" + keyVersion
                + ", keyHint=" + keyHint + "}";
    }

    /** 密文材料（仅包内可见；{@code toString} 脱敏）。 */
    record SecretMaterial(byte[] iv, byte[] ciphertext, String keyVersion) {
        SecretMaterial {
            iv = iv == null ? null : Arrays.copyOf(iv, iv.length);
            ciphertext = ciphertext == null ? null : Arrays.copyOf(ciphertext, ciphertext.length);
        }
    }
}
