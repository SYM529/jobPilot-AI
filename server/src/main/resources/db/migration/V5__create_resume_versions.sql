-- ============================================================================
-- V5: 创建 resume_versions 表（E.3-A1 交付，仅静态检查，禁止在本阶段执行）
-- ============================================================================
-- 依据：
--   · phase-d-database-design.md §2.5（L223-232）
--   · phase-d-ddl-spec.md §3.5（字段级规格，"依据最充分"）
--   · E.3-A1 正式裁决 U-3：current_version_id 外键需要"版本归属"可被数据库强制，
--     因此本表新增复合唯一键 uk_versions_user_resume_id (user_id, resume_id, id)
--     作为 V6 复合外键的被引用索引（DDL-spec §3.5 已含 UQ(user_id, id)、
--     UQ(resume_id, version_no)、UQ(user_id, resume_id, version_no)，本键是
--     在既有唯一键之上的**新增必要索引**，不改变任何列定义）。
--
-- 字段逐项核对（DDL-spec §3.5）：
--   id           BIGINT PK AUTO_INCREMENT   【明确】
--   user_id      BIGINT NOT NULL            【明确】（复合 FK 组成列）
--   resume_id    BIGINT NOT NULL            【明确】（复合 FK 组成列）
--   version_no   INT NOT NULL               【明确】
--   content_json JSON NOT NULL              【明确】（第一期存 {"text": "..."}）
--   source       ENUM('parse','user_edit','ai_tailored') NOT NULL 【明确】
--   content_hash CHAR(64) ascii_bin NOT NULL 【候选】（定长，G-T9）
--   created_at   DATETIME NOT NULL          【明确】（G-T8）
--
-- 刻意不做：
--   · 不加 updated_at —— "版本不可变/版本不可删"（DB L230），DDL-spec §3.5 已注明缺口；
--     U-4 只要求简历表（resumes）由数据库维护 updated_at，不涉及本表
--   · 不加 ON DELETE CASCADE —— 历史版本绝不因父行删除而丢失（软删除 + RESTRICT）
--   · 不写表级 COLLATE（G-T03 待决）
--
-- 依赖：V4（resumes）必须先执行——FK1 引用 resumes(user_id, id)
-- ============================================================================

CREATE TABLE resume_versions (
  id           BIGINT      NOT NULL AUTO_INCREMENT,
  user_id      BIGINT      NOT NULL,
  resume_id    BIGINT      NOT NULL,
  version_no   INT         NOT NULL,
  content_json JSON        NOT NULL,
  source       ENUM('parse', 'user_edit', 'ai_tailored') NOT NULL,
  content_hash CHAR(64)    CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
  created_at   DATETIME    NOT NULL,
  PRIMARY KEY (id),
  -- UQ1（DB L226）：同一简历版本号不重复
  UNIQUE KEY uk_versions_resume_no (resume_id, version_no),
  -- UQ2（DB L227）：供 claim_evidence(user_id, resume_version_id) 复合外键引用
  UNIQUE KEY uk_versions_user_id (user_id, id),
  -- UQ3（DB L228，建议采纳）：父表联合定位 + 防跨用户撞键
  UNIQUE KEY uk_versions_user_resume_no (user_id, resume_id, version_no),
  -- U-3：供 resumes(user_id, id, current_version_id) 复合外键引用的被引用索引
  UNIQUE KEY uk_versions_user_resume_id (user_id, resume_id, id),
  KEY idx_resume (resume_id),
  -- FK1（DB L229）：版本必须属于该用户的该简历（杜绝"A 用户版本挂 B 用户简历"）
  CONSTRAINT fk_versions_resume FOREIGN KEY (user_id, resume_id)
    REFERENCES resumes (user_id, id)
) ENGINE = InnoDB;
