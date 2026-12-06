-- ============================================================================
-- V3: 创建 user_profiles 表（E.2-D2 交付，仅静态检查，禁止在本阶段执行）
-- ============================================================================
-- 依据：
--   · phase-d-ddl-spec.md §3.2（user_profiles 字段级规格）+ §3.0 全局约定
--   · phase-d-database-design.md §2.2 L211（列集合、UQ、软删除=否）
--   · E.2-D1 正式裁决：U-2 upsert（依赖本表的 uk_profiles_user 唯一键）；
--     U-6 target_roles/workplace_prefs = 字符串数组（JSON 列，结构 provisional 已转正）
--
-- 逐字段核对（DDL-spec §3.2 L182-192）：
--   id            BIGINT PK AUTO_INCREMENT            【明确】
--   user_id       BIGINT FK→users(id)；UQ             【明确】
--   headline      VARCHAR(200) NULL                   【候选】（DDL-spec 候选，照抄）
--   summary       TEXT NULL                           【候选】（照抄）
--   location      VARCHAR(128) NULL                   【候选】（照抄）
--   years_experience —— 不建列（Q-05 待决，DDL-spec【待决】；DB §4"以 claims 为准"）
--   target_roles  JSON NULL                           【明确】
--   workplace_prefs JSON NULL                         【明确】
--   created_at    DATETIME NOT NULL                   【明确】（G-T8）
--   约束：UNIQUE KEY uk_profiles_user (user_id)；KEY idx_user (user_id)；
--         FOREIGN KEY (user_id) REFERENCES users(id)（L192）
--
-- 刻意不做（与冻结设计/待决项一致，不擅自补充）：
--   · 不加 updated_at —— Q-02 全局待决（E.2-D2 报告已登记：upsert 的 UPDATE 分支
--     只写内容列，created_at 不被触碰）
--   · 不写表级 COLLATE —— G-T03 待决，继承库默认（G-T6）
--   · headline/summary/location 的候选长度为 ddl-spec 原值，未因 D1 U-3/U-4 改动——
--     U-3 的 2000 是应用层校验，不是列变更（TEXT 语义不变）
--
-- 与既有迁移的关系：依赖 V1 的 users(id)（外键目标）
-- 硬约束：目标库 MySQL >= 8.0.16（DatabaseVersionGuard 启动断言）
-- ============================================================================

CREATE TABLE user_profiles (
  id              BIGINT       NOT NULL AUTO_INCREMENT,
  user_id         BIGINT       NOT NULL,
  headline        VARCHAR(200) NULL,
  summary         TEXT         NULL,
  location        VARCHAR(128) NULL,
  target_roles    JSON         NULL,
  workplace_prefs JSON         NULL,
  created_at      DATETIME     NOT NULL,
  PRIMARY KEY (id),
  UNIQUE KEY uk_profiles_user (user_id),
  KEY idx_user (user_id),
  CONSTRAINT fk_profiles_user FOREIGN KEY (user_id) REFERENCES users(id)
) ENGINE = InnoDB;
