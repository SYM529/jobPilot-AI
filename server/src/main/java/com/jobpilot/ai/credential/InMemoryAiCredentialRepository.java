package com.jobpilot.ai.credential;

import java.time.Clock;
import java.time.Instant;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;

/**
 * 内存实现（{@code app.persistence.mode=memory}）：仅适合本地与测试，重启丢失。
 *
 * <p>键为 {@code userId + "|" + provider}，与唯一键 {@code uk_cred_user_provider} 同构；
 * 不提供新密文时沿用旧值，与 JDBC 实现的 COALESCE 行为一致。
 */
public class InMemoryAiCredentialRepository implements AiCredentialRepository {

    private final Map<String, UserAiCredential> store = new ConcurrentHashMap<>();

    private final AtomicLong sequence = new AtomicLong(0);

    private final Clock clock;

    public InMemoryAiCredentialRepository(Clock clock) {
        this.clock = Objects.requireNonNull(clock, "clock 不能为 null");
    }

    @Override
    public UserAiCredential save(SecretDraft draft) {
        Objects.requireNonNull(draft, "draft 不能为 null");
        String key = key(draft.userId(), draft.provider());
        Instant now = draft.now() == null ? clock.instant() : draft.now();
        UserAiCredential previous = store.get(key);
        if (previous == null && !draft.hasNewSecret()) {
            throw new IllegalArgumentException("首次保存必须提供密钥");
        }
        UserAiCredential saved = new UserAiCredential(
                previous == null ? sequence.incrementAndGet() : previous.id(),
                draft.userId(),
                draft.provider(),
                draft.baseUrl(),
                draft.model(),
                draft.hasNewSecret() ? draft.keyCiphertext() : previous.withSecretAccess().ciphertext(),
                draft.hasNewSecret() ? draft.keyIv() : previous.withSecretAccess().iv(),
                draft.hasNewSecret() ? draft.keyVersion() : previous.keyVersion(),
                draft.hasNewSecret() ? draft.keyFingerprint() : previous.keyFingerprint(),
                draft.hasNewSecret() ? draft.keyHint() : previous.keyHint(),
                "active",
                previous == null ? null : previous.lastVerifiedAt(),
                previous == null ? now : previous.createdAt(),
                now);
        store.put(key, saved);
        return saved;
    }

    @Override
    public Optional<UserAiCredential> findByUserIdAndProvider(long userId, String provider) {
        return Optional.ofNullable(store.get(key(userId, provider)));
    }

    @Override
    public boolean delete(long userId, String provider) {
        return store.remove(key(userId, provider)) != null;
    }

    @Override
    public void markVerification(long userId, String provider, boolean success, Instant now) {
        String key = key(userId, provider);
        store.computeIfPresent(key, (k, previous) -> new UserAiCredential(
                previous.id(), previous.userId(), previous.provider(), previous.baseUrl(),
                previous.model(), previous.withSecretAccess().ciphertext(),
                previous.withSecretAccess().iv(), previous.keyVersion(),
                previous.keyFingerprint(), previous.keyHint(),
                success ? "active" : "invalid", now,
                previous.createdAt(), previous.updatedAt()));
    }

    private static String key(long userId, String provider) {
        return userId + "|" + provider;
    }
}
