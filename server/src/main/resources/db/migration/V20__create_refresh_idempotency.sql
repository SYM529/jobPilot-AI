-- ============================================================================
-- V20: refresh_families / refresh_rotation_journal（E.22-A-R3d 落地）
-- ============================================================================
-- 依据：
--   · docs/design/E.22-A-R3b-server-idempotency-v20.md §3.1
--   · docs/design/E.22-A-R3b-server-idempotency-v20-addendum.md（Q4 / Q6）
--   · docs/design/E.22-A-R3c-decisions.md（D1 / D2，已批准）
--   · docs/reports/E.22-A-R3c-verification.md（V1–V4 / V7 实测通过）
--
-- 已批准裁决（不得偏离）：
--   · D1：三步顺序不可调整——① 建 refresh_families → ② 全量回填 → ③ 加 FK。
--     - 不给 user_sessions 增加 family_id 列（V2 已有该列）。
--     - 回填覆盖【所有】family（含历史已撤销 family），只增不改。
--     - family.revoked_at 仅当该 family 全部 session 已撤销时取 MAX(revoked_at)，
--       否则保持 NULL，避免把仍在使用的 family 误标为已撤销。
--   · D2：key_version 存 KID 字符串 VARCHAR(32) ascii_bin NOT NULL，
--     大小写敏感、按字节比较；旧密钥至少保留 24 小时。
--
-- 兼容与安全：
--   · rotation_key_hash 可空：迁移前已存在的 family 无法得知明文 key，
--     其幂等分支前置条件（hash 相等）永不成立，历史已撤销会话不会被错误恢复。
--   · 本迁移不修改 user_sessions 的任何现有行，只新增 FK 约束。
--   · 新外键的 ON DELETE / UPDATE 行为沿用全局惯例：默认 RESTRICT。
--
-- 执行前置：V1–V19 已执行；数据库已备份。
-- ============================================================================

-- ----------------------------------------------------------------------------
-- ① 创建 family 级表：rotationKey 的归属（一 family 一行）
--    rotation_key_hash 必须可空——迁移前的 family 无 key（D1-4）。
-- ----------------------------------------------------------------------------
CREATE TABLE refresh_families (
    family_id         CHAR(36)    CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    user_id           BIGINT      NOT NULL,
    rotation_key_hash CHAR(64)    CHARACTER SET ascii COLLATE ascii_bin NULL,
    created_at        DATETIME(3) NOT NULL,
    revoked_at        DATETIME(3) NULL,
    PRIMARY KEY (family_id),
    KEY idx_family_user (user_id, revoked_at),
    CONSTRAINT fk_family_user FOREIGN KEY (user_id) REFERENCES users(id)
) ENGINE = InnoDB;

-- ----------------------------------------------------------------------------
-- ② 全量回填：按 family_id 单列分组（UUID 全局唯一），覆盖所有 family
--    · rotation_key_hash 一律 NULL（迁移前无 key）
--    · created_at 取该 family 最早 session 时间
--    · revoked_at 仅在“该 family 全部 session 已撤销”时取 MAX(revoked_at)
--    · 只增不改：不更新任何 user_sessions 行
-- ----------------------------------------------------------------------------
INSERT INTO refresh_families (family_id, user_id, rotation_key_hash, created_at, revoked_at)
SELECT family_id,
       MIN(user_id),
       NULL,
       MIN(created_at),
       CASE WHEN MAX(revoked_at) IS NOT NULL
                 AND COUNT(*) = SUM(CASE WHEN revoked_at IS NOT NULL THEN 1 ELSE 0 END)
            THEN MAX(revoked_at) ELSE NULL END
FROM user_sessions
GROUP BY family_id;

-- ----------------------------------------------------------------------------
-- ③ 回填完成后添加外键（顺序不可颠倒，否则现有行会违反约束）
--    InnoDB 会自动为 family_id 补索引；不复用 uk_session_scope（user_id 打头）。
-- ----------------------------------------------------------------------------
ALTER TABLE user_sessions
    ADD CONSTRAINT fk_session_family FOREIGN KEY (family_id)
        REFERENCES refresh_families (family_id);

-- ----------------------------------------------------------------------------
-- ④ 幂等流水表：一次逻辑轮换一行（成功后才有行；不设 pending 状态）
--    uk_rotation_idem 是幂等键；expires_at = created_at + 10s（与 CONCURRENT_WINDOW 同值）。
--    successor_iv / successor_ct 为后继 refresh token 的 AES-256-GCM 密文；
--    key_version 存 KID（D2），解密时按 KID 精确选键。
-- ----------------------------------------------------------------------------
CREATE TABLE refresh_rotation_journal (
    id                BIGINT        NOT NULL AUTO_INCREMENT,
    user_id           BIGINT        NOT NULL,
    family_id         CHAR(36)      CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    old_token_hash    CHAR(64)      CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    rotation_key_hash CHAR(64)      CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    new_session_id    BIGINT        NOT NULL,
    successor_iv      VARBINARY(12) NOT NULL,
    successor_ct      VARBINARY(256) NOT NULL,
    key_version       VARCHAR(32)   CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    created_at        DATETIME(3)   NOT NULL,
    expires_at        DATETIME(3)   NOT NULL,
    PRIMARY KEY (id),
    UNIQUE KEY uk_rotation_idem (old_token_hash, rotation_key_hash),
    KEY idx_rotation_expires (expires_at),
    KEY idx_rotation_family (user_id, family_id),
    CONSTRAINT fk_rotation_user FOREIGN KEY (user_id) REFERENCES users(id),
    CONSTRAINT fk_rotation_family FOREIGN KEY (family_id)
        REFERENCES refresh_families (family_id),
    CONSTRAINT fk_rotation_session FOREIGN KEY (new_session_id)
        REFERENCES user_sessions (id)
) ENGINE = InnoDB;
