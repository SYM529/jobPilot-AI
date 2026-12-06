-- ============================================================================
-- V8: 创建 job_field_provenance 表（E.3-B 交付，仅静态检查，禁止在本阶段执行）
-- ============================================================================
-- 依据：
--   · phase-d-database-design.md §2.7c（L344-353）
--   · phase-d-ddl-spec.md §3.10（字段级规格，含生成列方案）
--
-- 字段核对：
--   id             BIGINT PK AUTO_INCREMENT                       【明确】
--   user_id        BIGINT NOT NULL FK→users(id)                   【明确】
--   job_id         BIGINT NOT NULL FK→jobs(id)                    【明确】
--   field_name     VARCHAR(128) NOT NULL                          【候选】（由生成列反推上限）
--   field_value_text TEXT NOT NULL                                【候选】
--   source_type    ENUM('platform','user_edit','ai_inferred') NOT NULL 【明确】
--   source_ref     VARCHAR(512) NULL                              【候选】（MVP 存 source_url/platform）
--   version_no     INT NOT NULL                                   【明确】
--   changed_at     DATETIME NOT NULL                              【明确】
--   changed_by     —— **本迁移不含该列**：ddl-spec §3.10 L442 标注类型【待决】Q-14
--                     （BIGINT 用户 id 还是 VARCHAR 系统标识无依据）。按"不得自行改 DDL"，
--                     待 Q-14 裁决后以新迁移 ALTER 补充；本阶段代码不写该列。
--   is_current     TINYINT(1) NOT NULL DEFAULT 1                  【候选】（BOOL = TINYINT(1)）
--   current_field  VARCHAR(128) GENERATED ALWAYS AS
--                    (IF(is_current = 1, field_name, NULL)) STORED 【明确】（DB L347 逐字）
--
-- 约束（原文明确）：
--   UNIQUE uk_current (job_id, current_field)        同一岗位同一字段仅一条 current
--                                                    （历史行 current_field=NULL，多 NULL 允许）
--   UNIQUE uk_provenance_job_field_version (job_id, field_name, version_no)  防同版本重复
--   KEY idx_job (job_id)、KEY idx_user (user_id)
--   FK fk_provenance_user (user_id) → users(id)
--   FK fk_provenance_job (job_id) → jobs(id)         单列（设计原文，非复合）
--
-- 事务规则（DB L350）：服务层"先 UPDATE 旧行 is_current=0，再 INSERT 新行 is_current=1"，
-- 同一事务；生成列唯一索引在并发下会拒绝中间态，事务回滚保护。
-- 依赖：V7（jobs）与 V1（users）必须先执行。
-- ============================================================================

CREATE TABLE job_field_provenance (
  id               BIGINT       NOT NULL AUTO_INCREMENT,
  user_id          BIGINT       NOT NULL,
  job_id           BIGINT       NOT NULL,
  field_name       VARCHAR(128) NOT NULL,
  field_value_text TEXT         NOT NULL,
  source_type      ENUM('platform', 'user_edit', 'ai_inferred') NOT NULL,
  source_ref       VARCHAR(512) NULL,
  version_no       INT          NOT NULL,
  changed_at       DATETIME     NOT NULL,
  is_current       TINYINT(1)   NOT NULL DEFAULT 1,
  current_field    VARCHAR(128) GENERATED ALWAYS AS
                     (IF(is_current = 1, field_name, NULL)) STORED,
  PRIMARY KEY (id),
  UNIQUE KEY uk_current (job_id, current_field),
  UNIQUE KEY uk_provenance_job_field_version (job_id, field_name, version_no),
  KEY idx_job (job_id),
  KEY idx_user (user_id),
  CONSTRAINT fk_provenance_user FOREIGN KEY (user_id) REFERENCES users (id),
  CONSTRAINT fk_provenance_job FOREIGN KEY (job_id) REFERENCES jobs (id)
) ENGINE = InnoDB;
