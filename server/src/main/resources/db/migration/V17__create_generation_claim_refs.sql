-- ============================================================================
-- V17: generation_claim_refs（生成内容 → 事实追溯）
-- ============================================================================
-- 依据：docs/phase-d/phase-d-ddl-spec.md §3.8（DB §2.7b L334-342）
-- 本表无待决项（Q 系列不涉及），字段/约束按冻结规格落地。
--
-- 父键前置（均已在既有迁移中建立，本迁移不新增父表索引）：
--   · FK-C7  claims(user_id, claim_id)            ← V13 uk_claims_user_claim
--   · FK-C8  claim_evidence(user_id, evidence_id, claim_id)
--                                                 ← V14 uk_evidence_user_ev_claim
--   · FK-C9  application_versions(user_id, id)    ← V16 uk_appver_user_row
--
-- 约束语义（严格按规格）：
--   · UNIQUE(application_version_id, bullet_index, claim_id)：同一版本同一槽位不得重复引用同一条事实
--     （规格明确该唯一键**不含 user_id**——application_version_id 是全局唯一主键，语义安全）
--   · evidence_id 可空：MySQL 复合外键在任一列为 NULL 时不校验（MATCH SIMPLE），
--     因此"仅当 evidence_id 非空时约束证据存在"由外键天然满足，无需额外 CHECK。
--   · 列序铁律：FK 列表序必须与父表唯一键列序完全一致（§5.1）。
--
-- 执行前置：V16 已建（application_versions）；数据库已备份。本文件未执行。
-- ============================================================================

CREATE TABLE generation_claim_refs (
    id                      BIGINT      NOT NULL AUTO_INCREMENT,
    user_id                 BIGINT      NOT NULL,
    application_version_id  BIGINT      NOT NULL,
    bullet_index            INT         NOT NULL,
    claim_id                VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    evidence_id             VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NULL,
    claim_role              ENUM('primary','supporting') NOT NULL,
    created_at              DATETIME    NOT NULL DEFAULT CURRENT_TIMESTAMP,
    PRIMARY KEY (id),
    UNIQUE KEY uk_genrefs_version_bullet_claim (application_version_id, bullet_index, claim_id),
    KEY idx_version (application_version_id),
    KEY idx_claim (claim_id),
    KEY idx_user (user_id),
    CONSTRAINT fk_genrefs_user_claim
        FOREIGN KEY (user_id, claim_id) REFERENCES claims (user_id, claim_id),
    CONSTRAINT fk_genrefs_user_evidence_claim
        FOREIGN KEY (user_id, evidence_id, claim_id)
        REFERENCES claim_evidence (user_id, evidence_id, claim_id),
    CONSTRAINT fk_genrefs_user_version
        FOREIGN KEY (user_id, application_version_id) REFERENCES application_versions (user_id, id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;
