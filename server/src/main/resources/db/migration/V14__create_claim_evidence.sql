-- ============================================================================
-- V14: 创建 claim_evidence 表（E.4-D 交付，仅静态检查，禁止在本阶段执行）
-- ============================================================================
-- 依据：
--   · phase-d-database-design.md §2.7（L260-332）
--   · phase-d-ddl-spec.md §3.7（字段级规格）、§6.1（CHECK 表达式）
--
-- 建表顺序依赖：users(V1) → resume_versions(V5) → action_logs(V12)
--               → claims(V13) → claim_evidence(本迁移)
--
-- 字段逐项核对（ddl-spec §3.7）：
--   id                        BIGINT PK AUTO_INCREMENT          【明确】
--   user_id                   BIGINT NOT NULL                  【明确】
--   claim_id                  VARCHAR(64) ascii_bin NOT NULL   【明确】（指向具体版本）
--   claim_family_id           VARCHAR(64) ascii_bin NOT NULL   【明确】（逻辑事实）
--   resume_version_id         BIGINT NULL                      【明确】（resume_excerpt 必填）
--   evidence_id               VARCHAR(64) ascii_bin NOT NULL   【明确】
--   evidence_type             ENUM(3 值) NOT NULL              【明确】
--   evidence_text             TEXT NOT NULL                    【候选】（逐字原文/陈述原文）
--   locator                   JSON NULL                        【明确】
--   statement_source          ENUM(3 值) NULL                  【明确】
--   stated_at                 DATETIME NULL                    【候选】
--   confirmation_log_id       BIGINT NULL                      【明确】
--   doc_key                   VARCHAR(512) NULL                【候选】
--   doc_page                  INT NULL                         【候选】
--   file_sha256               CHAR(64) ascii_bin NULL          【候选】（G-T9）
--   excerpt_hash              CHAR(64) ascii_bin NULL          【候选】（G-T9）
--   created_at                DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP 【明确】
--   superseded_by_evidence_id VARCHAR(64) ascii_bin NULL       【明确】
--
-- 唯一键 4 项（原文明确 L324-330，列序被外键依赖，不可调整）：
--   uk_evidence_user            (user_id, evidence_id)
--   uk_evidence_user_ev_claim   (user_id, evidence_id, claim_id)
--   uk_evidence_user_family_ev  (user_id, claim_family_id, evidence_id)  ← superseded 自引用 FK
--   uk_evidence_user_claim_family_ev (user_id, claim_id, claim_family_id, evidence_id) 防御性
--
-- 外键 4 项（原文明确 L263-277）：
--   FK1 (user_id, claim_id, claim_family_id) → claims(user_id, claim_id, claim_family_id)
--       —— 一条外键同时保证：证据属于该用户、Claim 版本存在、证据 family 与该版本一致
--   FK2 (user_id, resume_version_id) → resume_versions(user_id, id)
--       —— 证据锚定的版本属于同一用户
--   FK3 (user_id, confirmation_log_id) → action_logs(user_id, id)
--       —— 确认记录属于同一用户
--   FK4 (user_id, claim_family_id, superseded_by_evidence_id) → claim_evidence(user_id, claim_family_id, evidence_id)
--       —— 替代目标同用户、同逻辑事实，**允许跨 Claim 版本**
--
-- CHECK（§6.1；CHK-3 的 locator 非空部分见下方说明）：
--   CHK-1 resume_excerpt → confirmation_log_id IS NULL
--   CHK-2 user_statement → confirmation_log_id IS NOT NULL
--   CHK-3 resume_excerpt → resume_version_id IS NOT NULL
--         注：原文还要求 locator 非空，但"JSON 非空"需 JSON_CONTAINS_PATH 等表达式，
--         其键名/是否允许 page 为空属 **Q-25 待决**（ddl-spec §6.2）。
--         本迁移只落地【明确】部分，locator 四要素由应用层（ClaimEvidence 构造器）
--         强校验；待 Q-25 裁决后再补库级约束。
--   CHK-4 user_statement → resume_version_id IS NULL AND statement_source IS NOT NULL
--   CHK-5 supporting_doc → doc_key IS NOT NULL
--   CHK-6 禁止自指：superseded_by_evidence_id <> evidence_id
--
-- 索引（原文明确 L331）：idx_claim、idx_resume_version、idx_user、idx_superseded、idx_family。
-- 删除语义：不使用 CASCADE。证据是审计资产，父行删除必须被 RESTRICT 挡住。
-- ============================================================================

CREATE TABLE claim_evidence (
    id                        BIGINT       NOT NULL AUTO_INCREMENT,
    user_id                   BIGINT       NOT NULL,
    claim_id                  VARCHAR(64)  CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    claim_family_id           VARCHAR(64)  CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    resume_version_id         BIGINT       NULL,
    evidence_id               VARCHAR(64)  CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    evidence_type             ENUM('resume_excerpt', 'user_statement', 'supporting_doc') NOT NULL,
    evidence_text             TEXT         NOT NULL,
    locator                   JSON         NULL,
    statement_source          ENUM('onboarding', 'manual_edit', 'review_queue') NULL,
    stated_at                 DATETIME     NULL,
    confirmation_log_id       BIGINT       NULL,
    doc_key                   VARCHAR(512) NULL,
    doc_page                  INT          NULL,
    file_sha256               CHAR(64)     CHARACTER SET ascii COLLATE ascii_bin NULL,
    excerpt_hash              CHAR(64)     CHARACTER SET ascii COLLATE ascii_bin NULL,
    created_at                DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP,
    superseded_by_evidence_id VARCHAR(64)  CHARACTER SET ascii COLLATE ascii_bin NULL,
    PRIMARY KEY (id),
    UNIQUE KEY uk_evidence_user (user_id, evidence_id),
    UNIQUE KEY uk_evidence_user_ev_claim (user_id, evidence_id, claim_id),
    UNIQUE KEY uk_evidence_user_family_ev (user_id, claim_family_id, evidence_id),
    UNIQUE KEY uk_evidence_user_claim_family_ev
        (user_id, claim_id, claim_family_id, evidence_id),
    KEY idx_claim (claim_id),
    KEY idx_resume_version (resume_version_id),
    KEY idx_user (user_id),
    KEY idx_superseded (superseded_by_evidence_id),
    KEY idx_family (user_id, claim_family_id),
    CONSTRAINT fk_evidence_user FOREIGN KEY (user_id) REFERENCES users (id),
    CONSTRAINT fk_evidence_claim
        FOREIGN KEY (user_id, claim_id, claim_family_id)
        REFERENCES claims (user_id, claim_id, claim_family_id),
    CONSTRAINT fk_evidence_resume_version
        FOREIGN KEY (user_id, resume_version_id)
        REFERENCES resume_versions (user_id, id),
    CONSTRAINT fk_evidence_confirmation_log
        FOREIGN KEY (user_id, confirmation_log_id)
        REFERENCES action_logs (user_id, id),
    CONSTRAINT fk_evidence_superseded_by
        FOREIGN KEY (user_id, claim_family_id, superseded_by_evidence_id)
        REFERENCES claim_evidence (user_id, claim_family_id, evidence_id),
    CONSTRAINT chk_evidence_excerpt_no_confirmation
        CHECK (evidence_type <> 'resume_excerpt' OR confirmation_log_id IS NULL),
    CONSTRAINT chk_evidence_statement_needs_confirmation
        CHECK (evidence_type <> 'user_statement' OR confirmation_log_id IS NOT NULL),
    CONSTRAINT chk_evidence_excerpt_needs_version
        CHECK (evidence_type <> 'resume_excerpt' OR resume_version_id IS NOT NULL),
    CONSTRAINT chk_evidence_statement_shape
        CHECK (evidence_type <> 'user_statement'
               OR (resume_version_id IS NULL AND statement_source IS NOT NULL)),
    CONSTRAINT chk_evidence_doc_needs_key
        CHECK (evidence_type <> 'supporting_doc' OR doc_key IS NOT NULL),
    CONSTRAINT chk_evidence_no_self_supersede
        CHECK (superseded_by_evidence_id IS NULL
               OR superseded_by_evidence_id <> evidence_id)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COLLATE = utf8mb4_0900_ai_ci
  COMMENT = 'E.4-D 事实证据（逐字原文 + 四要素定位；替代链同 family 可跨版本）';
