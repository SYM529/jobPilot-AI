-- ============================================================================
-- V13: 创建 claims 表（E.4-D 交付，仅静态检查，禁止在本阶段执行）
-- ============================================================================
-- 依据：
--   · phase-d-database-design.md §2.6（L234-258，D.2.4 三级身份模型）
--   · phase-d-ddl-spec.md §3.6（字段级规格）
--   · phase-d-claims-verifier.md §2.1（字段语义）
--
-- 字段逐项核对（ddl-spec §3.6）：
--   id                  BIGINT PK AUTO_INCREMENT                    【明确】
--   user_id             BIGINT NOT NULL FK→users(id)                【明确】
--   claim_family_id     VARCHAR(64) ascii_bin NOT NULL              【明确】（逻辑事实稳定身份）
--   claim_id            VARCHAR(64) ascii_bin NOT NULL              【明确】（单版本业务身份）
--   version_no          INT NOT NULL                                【明确】
--   claim_type          ENUM(6 值) NOT NULL                         【明确】（CV L35）
--   claim_text          TEXT NOT NULL                               【候选】
--   claim_text_hash     CHAR(64) ascii_bin NOT NULL                 【候选】（G-T9）
--   source_type         ENUM(3 值) NOT NULL                         【明确】
--   verification_status ENUM(3 值) NOT NULL                         【明确】
--   confidence          DECIMAL(4,3) NULL                           【候选】（仅提取置信度）
--   supersedes_id       BIGINT NULL                                 【明确】（首版 NULL）
--   created_at          DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP 【明确】（G-T8）
--   updated_at          DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP
--                       ON UPDATE CURRENT_TIMESTAMP                 【待决】Q-02 ——
--                       按 E.3-A1 U-4 已批准的"数据库自动维护"方案落地；
--                       本表语义为"状态变更时间"（旧行内容永不被覆盖）
--   deleted_at          DATETIME NULL                               【明确】（软删除：是）
--   （valid_until 按 §3.6「MVP 不建列」排除）
--
-- 唯一键 6 项（原文明确 L245-253，列序不可调整——被复合外键依赖）：
--   uk_claims_user_claim    (user_id, claim_id)
--   uk_claims_user_row      (user_id, id)                       供子表复合外键
--   uk_claims_user_family_ver (user_id, claim_family_id, version_no)
--   uk_claims_user_claim_family (user_id, claim_id, claim_family_id)  供 claim_evidence FK1
--   uk_claims_user_family_row (user_id, claim_family_id, id)     供 supersedes 复合外键
--   uk_claims_user_type_hash  (user_id, claim_type, claim_text_hash)
--
-- 复合外键（原文明确 L255）：supersedes 只能指向同用户、同 family 的上一版。
-- 索引（原文明确 L256）：idx_user_type、idx_status、idx_family。
--
-- CHECK：原文未要求（confidence 的 0–1 边界 → Q-11 待决），故本迁移**不加 CHECK**；
--   范围校验在领域层（Claim 构造器），待 Q-11 裁决后如需库级约束再补增量迁移。
-- ============================================================================

CREATE TABLE claims (
    id                  BIGINT       NOT NULL AUTO_INCREMENT,
    user_id             BIGINT       NOT NULL,
    claim_family_id     VARCHAR(64)  CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    claim_id            VARCHAR(64)  CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    version_no          INT          NOT NULL,
    claim_type          ENUM('skill', 'experience', 'education',
                             'project', 'achievement', 'certification') NOT NULL,
    claim_text          TEXT         NOT NULL,
    claim_text_hash     CHAR(64)     CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    source_type         ENUM('resume_parsed', 'user_provided', 'ai_extracted') NOT NULL,
    verification_status ENUM('verified', 'needs_review', 'rejected') NOT NULL,
    confidence          DECIMAL(4, 3) NULL,
    supersedes_id       BIGINT       NULL,
    created_at          DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at          DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP
                                     ON UPDATE CURRENT_TIMESTAMP,
    deleted_at          DATETIME     NULL,
    PRIMARY KEY (id),
    UNIQUE KEY uk_claims_user_claim (user_id, claim_id),
    UNIQUE KEY uk_claims_user_row (user_id, id),
    UNIQUE KEY uk_claims_user_family_ver (user_id, claim_family_id, version_no),
    UNIQUE KEY uk_claims_user_claim_family (user_id, claim_id, claim_family_id),
    UNIQUE KEY uk_claims_user_family_row (user_id, claim_family_id, id),
    UNIQUE KEY uk_claims_user_type_hash (user_id, claim_type, claim_text_hash),
    KEY idx_user_type (user_id, claim_type),
    KEY idx_status (verification_status),
    KEY idx_family (user_id, claim_family_id),
    CONSTRAINT fk_claims_user FOREIGN KEY (user_id) REFERENCES users (id),
    CONSTRAINT fk_claims_supersedes
        FOREIGN KEY (user_id, claim_family_id, supersedes_id)
        REFERENCES claims (user_id, claim_family_id, id)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COLLATE = utf8mb4_0900_ai_ci
  COMMENT = 'E.4-D 事实库（三级身份：family / claim_id / version_no；旧行永不覆盖）';
