-- ============================================================================
-- V16: application_versions（投递内容版本）
-- ============================================================================
-- 依据：docs/phase-d/phase-d-ddl-spec.md §3.13（DB §2.13 L390-395）
-- 已批准裁决：
--   · Q-17（本阶段落地）：cause ENUM('create','user_edit','refine','regenerate')
--       cause = 材料版本产生的**业务动作**；generator = 生成实现/来源标识。
--       二者语义独立、不得混用（不得把生成器标识写进 cause）。
--   · Q-18（本阶段落地）：复合外键 (user_id, application_id) → applications(user_id, id)。
--       父键：V15 已建 uk_applications_user_row (user_id, id)。
--       语义：版本只能挂到"同用户自己的申请"下，跨用户挂接在数据库层不可能。
--
-- 未裁决项的处理（不擅自补充规则）：
--   · 全局 G-01（FK 的 ON DELETE/ON UPDATE 行为）未裁决 → **不显式声明**，
--     使用 MySQL 默认 RESTRICT（与 V1–V15 一致，不擅自引入级联删除）。
--   · content_json 的结构（纯文本如何编码）属实现细节，不在本迁移内约束。
--
-- 索引与列序（ddl-spec §5.1「列序铁律」：被引用列必须是某索引最左前缀且顺序一致）：
--   · uk_appver_user_app_row (user_id, application_id, id)
--       → 供 approvals 三元组 FK (user_id, application_id, application_version_id) 使用（FK-C10）
--   · uk_appver_user_row (user_id, id)
--       → 供 generation_claim_refs FK (user_id, application_version_id) 使用（FK-C9）
--   · uk_appver_app_kind_no (application_id, kind, version_no)  → 业务唯一（同一申请同类材料版本号唯一）
--   · idx_app (application_id)
--
-- 执行前置：Flyway 引擎（E.7-C 已接入 spring-boot-starter-flyway + flyway-mysql）；
--           迁移前必须完成数据库备份（见 E.7-B 备份方案）。
-- 本文件仅静态编写，未在任何环境执行。
-- ============================================================================

CREATE TABLE application_versions (
    id              BIGINT       NOT NULL AUTO_INCREMENT,
    user_id         BIGINT       NOT NULL,
    application_id  BIGINT       NOT NULL,
    version_no      INT          NOT NULL,
    kind            ENUM('resume','cover','greeting','reply') NOT NULL,
    content_json    JSON         NOT NULL,
    content_hash    CHAR(64)     CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    cause           ENUM('create','user_edit','refine','regenerate') NOT NULL,
    generator       VARCHAR(64)  NULL,
    created_at      DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP,
    PRIMARY KEY (id),
    UNIQUE KEY uk_appver_user_app_row (user_id, application_id, id),
    UNIQUE KEY uk_appver_user_row (user_id, id),
    UNIQUE KEY uk_appver_app_kind_no (application_id, kind, version_no),
    KEY idx_app (application_id),
    CONSTRAINT fk_appver_user_app
        FOREIGN KEY (user_id, application_id) REFERENCES applications (user_id, id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;
