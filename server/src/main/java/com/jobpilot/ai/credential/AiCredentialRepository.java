package com.jobpilot.ai.credential;

import java.util.Optional;

/**
 * 用户模型密钥仓储端口（E.24-A）。
 *
 * <p>所有读写都带 {@code userId}，不提供"只按 id 任意读写"的入口，
 * 与项目其它仓储的越权防护约定一致。
 *
 * <p>写入采用 upsert（唯一键 {@code (user_id, provider)}）：同一供应商覆盖即轮换。
 */
public interface AiCredentialRepository {

    /** 当前支持的供应商取值（OpenAI 兼容协议）。 */
    String PROVIDER_OPENAI_COMPATIBLE = "openai_compatible";

    /** 保存或覆盖；{@code null} 密文参数表示沿用已存密文（只改 model/baseUrl）。 */
    UserAiCredential save(SecretDraft draft);

    /** 查询；跨用户等同不存在。 */
    Optional<UserAiCredential> findByUserIdAndProvider(long userId, String provider);

    /** 删除；返回是否有行被删除。 */
    boolean delete(long userId, String provider);

    /** 标记验证结果：成功刷新 {@code last_verified_at} 并恢复 active；失败置 invalid。 */
    void markVerification(long userId, String provider, boolean success, java.time.Instant now);

    /** 保存用草稿（密文可空，空 = 保留旧密文）。 */
    record SecretDraft(
            long userId,
            String provider,
            String baseUrl,
            String model,
            byte[] keyCiphertext,
            byte[] keyIv,
            String keyVersion,
            String keyFingerprint,
            String keyHint,
            java.time.Instant now) {

        public boolean hasNewSecret() {
            return keyCiphertext != null;
        }
    }
}
