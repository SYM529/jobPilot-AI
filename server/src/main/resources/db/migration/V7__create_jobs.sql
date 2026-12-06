-- ============================================================================
-- V7: 创建 jobs 表（E.3-B 交付，仅静态检查，禁止在本阶段执行）
-- ============================================================================
-- 依据：
--   · phase-d-database-design.md §2.9（L365-371）
--   · phase-d-ddl-spec.md §3.9（字段级规格）
--   · 与 V4 一致的时间方案（updated_at 由数据库自动维护）
--
-- 字段逐项核对（DDL-spec §3.9）：
--   id                  BIGINT PK AUTO_INCREMENT                    【明确】
--   user_id             BIGINT NOT NULL FK→users(id)                【明确】
--   source_platform     VARCHAR(32) NOT NULL                        【候选】
--   source_job_id       VARCHAR(128) NULL                           【候选】（手动导入通常 NULL）
--   canonical_url       VARCHAR(1024) NULL                          【候选】
--   dedupe_key          VARCHAR(255) NOT NULL                       【候选】（UQ 组成列；算法 Q-12）
--   raw_payload         JSON NULL                                   【明确】（手动导入写 NULL）
--   title               VARCHAR(255) NOT NULL                       【候选】
--   company             VARCHAR(255) NOT NULL                       【候选】
--   company_normalized  VARCHAR(255) NULL                           【候选】（idx）
--   location            VARCHAR(255) NULL                           【候选】
--   salary_text         VARCHAR(255) NULL                           【候选】
--   jd_text             MEDIUMTEXT NULL                             【候选】（JD 可能 >64KB）
--   jd_text_hash        CHAR(64) ascii_bin NULL                     【候选】（G-T9）
--   lifecycle_status    ENUM('active','closed','unknown') NOT NULL  【明确】（DB L366）
--   first_seen          DATETIME NOT NULL                           【候选】
--   last_seen           DATETIME NOT NULL                           【候选】
--   source_url          VARCHAR(1024) NULL                          【候选】（MVP 手动来源）
--   created_at          DATETIME NOT NULL                           【明确】（G-T8）
--   updated_at          DATETIME NOT NULL                           【待决】Q-02 —— 按 V4 的
--                       "数据库自动维护"方案实现（DEFAULT + ON UPDATE），待 Q-02 全局裁决
--   deleted_at          DATETIME NULL                               【明确】（软删除：是）
--
-- 约束（原文明确，L368）：
--   UNIQUE uk_jobs_user_platform_job (user_id, source_platform, source_job_id)
--     —— source_job_id 可空，MySQL 唯一索引允许多个 NULL（多条"无平台 ID"岗位可共存，
--        Q-13 待确认；本迁移照抄设计，不擅自收紧）
--   UNIQUE uk_jobs_user_dedupe (user_id, dedupe_key)
--   KEY idx_user_status (user_id, lifecycle_status)
--   KEY idx_user_dedupe (user_id, dedupe_key)
--   KEY idx_company_normalized (company_normalized)
--   FK (user_id) → users(id)
--
-- 刻意不做：
--   · 不建 company_id / user_edited_fields（D.2 已删除字段，禁止再建，L367）
--   · 不写表级 COLLATE（G-T03 待决）
--   · 不加级联删除（软删除 + 历史保留）
--
-- 说明：idx_user_dedupe 与 uk_jobs_user_dedupe 前缀重复——设计同时列出，按原样落地；
-- 若后续裁决可精简索引，走新的迁移。
-- 硬约束：目标库 MySQL >= 8.0.16
-- ============================================================================

CREATE TABLE jobs (
  id                 BIGINT        NOT NULL AUTO_INCREMENT,
  user_id            BIGINT        NOT NULL,
  source_platform    VARCHAR(32)   NOT NULL,
  source_job_id      VARCHAR(128)  NULL,
  canonical_url      VARCHAR(1024) NULL,
  dedupe_key         VARCHAR(255)  NOT NULL,
  raw_payload        JSON          NULL,
  title              VARCHAR(255)  NOT NULL,
  company            VARCHAR(255)  NOT NULL,
  company_normalized VARCHAR(255)  NULL,
  location           VARCHAR(255)  NULL,
  salary_text        VARCHAR(255)  NULL,
  jd_text            MEDIUMTEXT    NULL,
  jd_text_hash       CHAR(64)      CHARACTER SET ascii COLLATE ascii_bin NULL,
  lifecycle_status   ENUM('active', 'closed', 'unknown') NOT NULL,
  first_seen         DATETIME      NOT NULL,
  last_seen          DATETIME      NOT NULL,
  source_url         VARCHAR(1024) NULL,
  created_at         DATETIME      NOT NULL,
  updated_at         DATETIME      NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  deleted_at         DATETIME      NULL,
  PRIMARY KEY (id),
  UNIQUE KEY uk_jobs_user_platform_job (user_id, source_platform, source_job_id),
  UNIQUE KEY uk_jobs_user_dedupe (user_id, dedupe_key),
  KEY idx_user_status (user_id, lifecycle_status),
  KEY idx_user_dedupe (user_id, dedupe_key),
  KEY idx_company_normalized (company_normalized),
  CONSTRAINT fk_jobs_user FOREIGN KEY (user_id) REFERENCES users (id)
) ENGINE = InnoDB;
