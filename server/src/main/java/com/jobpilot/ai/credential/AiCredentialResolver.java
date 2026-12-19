package com.jobpilot.ai.credential;

import java.util.Optional;

/**
 * 为内部 AI 调用解析凭据（E.24-A §6.4）。
 *
 * <p>统一入口，所有需要真实模型的调用点都必须经过它，禁止各自直读环境变量构造 provider。
 *
 * <p>优先级：用户已配置的个人密钥 → （仅当 {@code allowOperatorKey=true}）平台密钥。
 * 两者皆无时返回 {@link Optional#empty()}，由调用方如实失败
 * （核验场景 → {@code UNCERTAIN} + 未配置原因；生成场景 → {@code 42212}）。
 */
public class AiCredentialResolver {

    private final AiCredentialRepository repository;

    private final AiCredentialCipher cipher;

    private final AiCredentialProperties properties;

    public AiCredentialResolver(
            AiCredentialRepository repository,
            AiCredentialCipher cipher,
            AiCredentialProperties properties) {
        this.repository = repository;
        this.cipher = cipher;
        this.properties = properties;
    }

    /** 个人密钥是否可用（BYOK 开启且已保存）。 */
    public boolean isConfigured(long userId) {
        return properties.isEnabled()
                && repository.findByUserIdAndProvider(
                        userId, AiCredentialRepository.PROVIDER_OPENAI_COMPATIBLE).isPresent();
    }

    /**
     * 解析本次调用应使用的凭据。
     *
     * @throws IllegalStateException 解密失败（fail-closed，不回落、不吞异常）
     */
    public Optional<ResolvedCredential> resolve(long userId) {
        if (properties.isEnabled()) {
            Optional<UserAiCredential> stored = repository.findByUserIdAndProvider(
                    userId, AiCredentialRepository.PROVIDER_OPENAI_COMPATIBLE);
            if (stored.isPresent()) {
                return Optional.of(decrypt(stored.get()));
            }
        }
        // 平台密钥兜底默认关闭；本阶段没有可注入的 operator provider，因此返回空
        return Optional.empty();
    }

    private ResolvedCredential decrypt(UserAiCredential stored) {
        UserAiCredential.SecretMaterial material = stored.withSecretAccess();
        String plaintext = cipher.decrypt(
                material.iv(), material.ciphertext(), material.keyVersion(),
                stored.userId(), stored.provider());
        return new ResolvedCredential(
                stored.provider(), stored.baseUrl(), stored.model(), plaintext, false);
    }
}
