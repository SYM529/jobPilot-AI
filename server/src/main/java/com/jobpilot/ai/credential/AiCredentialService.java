package com.jobpilot.ai.credential;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Clock;
import java.time.Instant;
import java.util.HexFormat;
import java.util.Optional;

/**
 * 用户模型密钥的保存、读取（掩码）、删除与连接测试编排（E.24-A §5）。
 *
 * <p>明文密钥只在 {@link #save} 与 {@link #test} 的入参里短暂出现：
 * 保存后立即加密并丢弃；测试时直接交给内部 AI 服务，不落库、不入日志。
 *
 * <p>不提供任何"读回明文"的方法。
 */
public class AiCredentialService {

    private final AiCredentialRepository repository;

    private final AiCredentialCipher cipher;

    private final AiCredentialProperties properties;

    private final BaseUrlPolicy baseUrlPolicy;

    private final CredentialTestRateLimiter rateLimiter;

    private final AiCredentialTestClient testClient;

    private final Clock clock;

    public AiCredentialService(
            AiCredentialRepository repository,
            AiCredentialCipher cipher,
            AiCredentialProperties properties,
            BaseUrlPolicy baseUrlPolicy,
            CredentialTestRateLimiter rateLimiter,
            AiCredentialTestClient testClient,
            Clock clock) {
        this.repository = repository;
        this.cipher = cipher;
        this.properties = properties;
        this.baseUrlPolicy = baseUrlPolicy;
        this.rateLimiter = rateLimiter;
        this.testClient = testClient;
        this.clock = clock;
    }

    /** 掩码视图；未配置时 {@code configured=false}（HTTP 200，不是 404）。 */
    public CredentialView view(long userId) {
        ensureEnabled();
        return repository.findByUserIdAndProvider(
                        userId, AiCredentialRepository.PROVIDER_OPENAI_COMPATIBLE)
                .map(CredentialView::configured)
                .orElseGet(CredentialView::notConfigured);
    }

    /**
     * 保存或覆盖。
     *
     * @param apiKey 为 null/空白时沿用旧密文；首次保存必须提供
     */
    public CredentialView save(long userId, String provider, String rawBaseUrl, String model, String apiKey) {
        ensureEnabled();
        String normalizedProvider = normalizeProvider(provider);
        String normalizedBaseUrl = baseUrlPolicy.validate(rawBaseUrl);
        String normalizedModel = requireModel(model);
        boolean hasNewKey = apiKey != null && !apiKey.isBlank();
        Optional<UserAiCredential> existing =
                repository.findByUserIdAndProvider(userId, normalizedProvider);
        if (!hasNewKey && existing.isEmpty()) {
            throw new CredentialRejectedException("首次配置必须填写 API Key");
        }
        if (hasNewKey && apiKey.length() > 512) {
            throw new CredentialRejectedException("API Key 长度超出允许范围");
        }

        AiCredentialRepository.SecretDraft draft;
        if (hasNewKey) {
            AiCredentialCipher.EncryptedSecret encrypted =
                    cipher.encrypt(apiKey, userId, normalizedProvider);
            draft = new AiCredentialRepository.SecretDraft(
                    userId, normalizedProvider, normalizedBaseUrl, normalizedModel,
                    encrypted.ciphertext(), encrypted.iv(), encrypted.keyVersion(),
                    fingerprint(apiKey), hint(apiKey), clock.instant());
        } else {
            draft = new AiCredentialRepository.SecretDraft(
                    userId, normalizedProvider, normalizedBaseUrl, normalizedModel,
                    null, null, null, null, null, clock.instant());
        }
        return CredentialView.configured(repository.save(draft));
    }

    /** 删除；幂等（不存在也返回成功视图）。 */
    public CredentialView delete(long userId) {
        ensureEnabled();
        repository.delete(userId, AiCredentialRepository.PROVIDER_OPENAI_COMPATIBLE);
        return CredentialView.notConfigured();
    }

    /**
     * 连接测试：可用入参里的新 key，也可用已保存的 key。
     *
     * @throws CredentialTestRateLimitedException 超出限流（42902）
     */
    public CredentialTestResult test(
            long userId, String provider, String rawBaseUrl, String model, String apiKey) {
        ensureEnabled();
        if (!rateLimiter.tryAcquire(userId)) {
            throw new CredentialTestRateLimitedException();
        }
        String normalizedProvider = normalizeProvider(provider);
        String normalizedBaseUrl = baseUrlPolicy.validate(rawBaseUrl);
        String normalizedModel = requireModel(model);

        String effectiveKey = apiKey;
        if (effectiveKey == null || effectiveKey.isBlank()) {
            UserAiCredential stored = repository
                    .findByUserIdAndProvider(userId, normalizedProvider)
                    .orElseThrow(() -> new CredentialRejectedException("请先填写 API Key 或保存配置"));
            UserAiCredential.SecretMaterial material = stored.withSecretAccess();
            effectiveKey = cipher.decrypt(
                    material.iv(), material.ciphertext(), material.keyVersion(),
                    stored.userId(), stored.provider());
        }
        CredentialTestResult result =
                testClient.test(userId, normalizedProvider, normalizedBaseUrl, normalizedModel, effectiveKey);
        if (repository.findByUserIdAndProvider(userId, normalizedProvider).isPresent()) {
            repository.markVerification(userId, normalizedProvider, result.ok(), clock.instant());
        }
        return result;
    }

    private void ensureEnabled() {
        if (!properties.isEnabled()) {
            throw new CredentialFeatureDisabledException();
        }
    }

    private static String normalizeProvider(String provider) {
        String value = provider == null || provider.isBlank()
                ? AiCredentialRepository.PROVIDER_OPENAI_COMPATIBLE
                : provider.trim();
        if (!AiCredentialRepository.PROVIDER_OPENAI_COMPATIBLE.equals(value)) {
            throw new CredentialRejectedException("当前仅支持 OpenAI 兼容协议的模型服务商");
        }
        return value;
    }

    private static String requireModel(String model) {
        if (model == null || model.isBlank()) {
            throw new CredentialRejectedException("模型名不能为空");
        }
        String value = model.trim();
        if (value.length() > 128) {
            throw new CredentialRejectedException("模型名长度超出允许范围");
        }
        return value;
    }

    public static String fingerprint(String apiKey) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            return HexFormat.of().formatHex(
                    digest.digest(apiKey.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException ex) {
            throw new IllegalStateException("SHA-256 不可用", ex);
        }
    }

    /** 只保留末 4 位，用于掩码展示；不足 4 位则整串长度也隐去。 */
    public static String hint(String apiKey) {
        String trimmed = apiKey.strip();
        return trimmed.length() <= 4 ? "…" : "…" + trimmed.substring(trimmed.length() - 4);
    }

    /** 掩码视图（不含任何密钥材料）。 */
    public record CredentialView(
            boolean configured,
            String provider,
            String baseUrl,
            String model,
            String keyHint,
            String status,
            Instant lastVerifiedAt,
            Instant updatedAt) {

        static CredentialView configured(UserAiCredential credential) {
            return new CredentialView(true, credential.provider(), credential.baseUrl(),
                    credential.model(), credential.keyHint(), credential.status(),
                    credential.lastVerifiedAt(), credential.updatedAt());
        }

        static CredentialView notConfigured() {
            return new CredentialView(false, null, null, null, null, null, null, null);
        }
    }

    /** 输入不合法（映射 40001）。 */
    public static class CredentialRejectedException extends RuntimeException {
        public CredentialRejectedException(String message) {
            super(message);
        }
    }

    /** BYOK 未启用（映射 50101）。 */
    public static class CredentialFeatureDisabledException extends RuntimeException {
        public CredentialFeatureDisabledException() {
            super("个人模型密钥功能未启用");
        }
    }

    /** 测试限流（映射 42902）。 */
    public static class CredentialTestRateLimitedException extends RuntimeException {
        public CredentialTestRateLimitedException() {
            super("连接测试过于频繁，请稍后再试");
        }
    }
}
