-- ============================================================================
-- V1: 创建 users 表（E.2-C2-b 交付，仅静态检查，禁止在本阶段执行）
-- ============================================================================
-- 依据：
--   · phase-d-ddl-spec.md §3.1（users 字段级规格）+ §3.0 全局约定（G-T1/G-T4/G-T5/G-T6/G-T11）
--   · E.2-B1 人工裁决：Q-B 密码算法 = Argon2id（password_hash 容量足够，编码串约 97 字符）；
--     Q-03 status 取值 = active/disabled，类型 = VARCHAR(16) + CHECK（B1 记录的默认裁决）
--   · E.2-C2-b 提示词 §三.3：允许新增迁移 SQL 文件，但只能静态检查，不能执行
--
-- 刻意不做（与冻结设计/待决项一致，不擅自补充）：
--   · 不加 updated_at —— Q-02 全局待决（G-T8），users 字段清单未列
--   · 不写表级 COLLATE —— G-T03 待决，继承库默认 utf8mb4_0900_ai_ci（G-T6）
--   · 不加额外索引 —— ddl-spec §3.1「无额外索引（原文未列）」
--   · email 存储值由应用层 Emails.normalize() 规范化（trim + 小写）后再写入，
--     使唯一键判重语义确定（Q-04 缺口的工程处置，见 E.2-C2-b 报告）
--
-- 硬约束：目标库 MySQL >= 8.0.16（CHECK 生效的最低版本，DatabaseVersionGuard 启动断言）
-- ============================================================================

CREATE TABLE users (
  id            BIGINT       NOT NULL AUTO_INCREMENT,
  email         VARCHAR(254) NOT NULL,
  password_hash VARCHAR(255) NOT NULL,
  display_name  VARCHAR(64)  NOT NULL,
  status        VARCHAR(16)  NOT NULL,
  created_at    DATETIME     NOT NULL,
  deleted_at    DATETIME     NULL,
  PRIMARY KEY (id),
  UNIQUE KEY uk_users_email (email),
  -- E.2-B1 Q-03 裁决：取值集合与格式由 DB 层强制（MySQL >= 8.0.16 才生效）
  CONSTRAINT chk_users_status CHECK (status IN ('active', 'disabled'))
) ENGINE = InnoDB;
