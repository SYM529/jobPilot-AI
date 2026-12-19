-- ============================================================================
-- V23: user_ai_credentials（E.24-A 用户自带模型密钥 / BYOK）
-- ============================================================================
-- 依据：docs/design/E.24-A-user-provided-ai-key.md §3
--
-- 核心不变量：
--   1. 一人每供应商一行：uk_cred_user_provider (user_id, provider)；
--   2. 只存密文：key_ciphertext / key_iv / key_version，绝不明文入库；
--   3. AAD = userId|provider|keyVersion，密文不可跨行搬运；
--   4. key_hint 仅存末 4 位（掩码展示），key_fingerprint 仅存 SHA-256（变更检测）；
--   5. 状态机仅 active | invalid：provider 返回 401/403 时标记 invalid，
--      不删除行（用户仍可看到配置并修改）。
--
-- 回滚：删除 user_ai_credentials 表（表内只有密文，丢弃不损失业务数据，
--       但用户需重新填写密钥）。
-- ============================================================================

CREATE TABLE user_ai_credentials (
    id                BIGINT        NOT NULL AUTO_INCREMENT,
    user_id           BIGINT        NOT NULL,
    provider          VARCHAR(32)   NOT NULL,
    base_url          VARCHAR(512)  NOT NULL,
    model             VARCHAR(128)  NOT NULL,
    key_ciphertext    VARBINARY(4096) NOT NULL,
    key_iv            VARBINARY(16)   NOT NULL,
    key_version       VARCHAR(32)   NOT NULL,
    key_fingerprint   CHAR(64)      NOT NULL,
    key_hint          VARCHAR(16)   NOT NULL,
    status            ENUM('active','invalid') NOT NULL DEFAULT 'active',
    last_verified_at  DATETIME(3)   NULL,
    created_at        DATETIME(3)   NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    updated_at        DATETIME(3)   NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    PRIMARY KEY (id),
    UNIQUE KEY uk_cred_user_provider (user_id, provider),
    CONSTRAINT fk_cred_user FOREIGN KEY (user_id) REFERENCES users (id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
