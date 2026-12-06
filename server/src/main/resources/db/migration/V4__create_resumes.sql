-- ============================================================================
-- V4: 创建 resumes 表（E.3-A1 交付，仅静态检查，禁止在本阶段执行）
-- ============================================================================
-- 依据：
--   · phase-d-database-design.md §2.4（L218-221）
--   · phase-d-ddl-spec.md §3.4（字段级规格）
--   · E.3-A1 正式裁决：U-2（parse_status = VARCHAR + 三值 CHECK）、
--     U-4（updated_at 由数据库自动维护）、U-3（current_version_id 外键见 V6）
--
-- 字段逐项核对（DDL-spec §3.4）：
--   id                  BIGINT PK AUTO_INCREMENT            【明确】
--   user_id             BIGINT FK→users(id)                 【明确】
--   title               VARCHAR(200) NOT NULL               【候选】（照抄）
--   original_file_key   VARCHAR(512) NOT NULL               【候选】（照抄）
--   file_type           VARCHAR(32) NOT NULL                【候选】
--   file_sha256         CHAR(64) ascii_bin NOT NULL         【候选】（参与 UQ，定长）
--   parse_status        VARCHAR(16) NOT NULL                【U-2 裁决：VARCHAR】
--   current_version_id  BIGINT NULL                         【明确】（外键在 V6：
--                                                            因 resume_versions 依赖本表，
--                                                            循环依赖需先建表后 ALTER）
--   created_at          DATETIME NOT NULL                   【明确】（G-T8）
--   updated_at          DATETIME NOT NULL                   【U-4：数据库自动维护】
--   deleted_at          DATETIME NULL                       【明确】（软删除：是）
--
-- 约束（原文明确）：
--   UNIQUE uk_resumes_user_sha (user_id, file_sha256)   同用户同文件去重（DB L220）
--   UNIQUE uk_resumes_user_id  (user_id, id)            供复合外键引用（DB L220 / L231）
--   KEY idx_user (user_id)、KEY idx_parse_status (parse_status)（DB L221）
--
-- 刻意不做：
--   · 不写表级 COLLATE（G-T03 待决，继承库默认 utf8mb4_0900_ai_ci，G-T6）
--   · 不加 ON DELETE CASCADE（软删除 + 历史不可丢）
--   · 不在本文件建 current_version_id 外键（循环依赖，见 V6 说明）
--
-- 时间语义：DATETIME 按 UTC 存储（项目 G-T8 约定；依赖数据库会话时区为 UTC——
-- 与 V1/V2/V3 采用 NOW() 写入 created_at 的既有风格一致）。
-- 硬约束：目标库 MySQL >= 8.0.16（CHECK 生效的最低版本）
-- ============================================================================

CREATE TABLE resumes (
  id                 BIGINT       NOT NULL AUTO_INCREMENT,
  user_id            BIGINT       NOT NULL,
  title              VARCHAR(200) NOT NULL,
  original_file_key  VARCHAR(512) NOT NULL,
  file_type          VARCHAR(32)  NOT NULL,
  file_sha256        CHAR(64)     CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
  parse_status       VARCHAR(16)  NOT NULL,
  current_version_id BIGINT       NULL,
  created_at         DATETIME     NOT NULL,
  -- U-4：数据库自动维护（INSERT 初值 / UPDATE 自动刷新），不依赖应用层传值
  updated_at         DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  deleted_at         DATETIME     NULL,
  PRIMARY KEY (id),
  UNIQUE KEY uk_resumes_user_sha (user_id, file_sha256),
  UNIQUE KEY uk_resumes_user_id (user_id, id),
  KEY idx_user (user_id),
  KEY idx_parse_status (parse_status),
  CONSTRAINT fk_resumes_user FOREIGN KEY (user_id) REFERENCES users (id),
  -- U-2：只允许三个已批准状态进入数据库（MySQL >= 8.0.16 才真正生效）
  CONSTRAINT chk_resumes_parse_status
    CHECK (parse_status IN ('pending', 'succeeded', 'failed'))
) ENGINE = InnoDB;
