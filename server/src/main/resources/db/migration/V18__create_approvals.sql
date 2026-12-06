-- ============================================================================
-- V18: approvals（审批）
-- ============================================================================
-- 依据：docs/phase-d/phase-d-ddl-spec.md §3.14（DB §2.16 L407-473）
-- 已批准裁决：
--   · Q-19（本阶段落地）：approved_by BIGINT NULL + FOREIGN KEY (approved_by) → users(id)
--       可空（未使用 NULL 语义：批准发生时必写批准人）；不得改为 NOT NULL
--       （未来可能出现"无个人批准人"的系统动作，且规格明确可空）。
--       当前业务规则不变：批准人 = 认证用户本人（服务层保证），不引入代审批。
--   · Q-20（不改表）：action_logs.entity_id 维持 V12 的 BIGINT（与本表无关，仅登记）。
--   · Q-17/Q-18 的父表 application_versions 由 V16 建立（本表复合外键依赖它）。
--
-- 外键（列序铁律 §5.1）：
--   · FK-C10 (user_id, application_id, application_version_id)
--              → application_versions(user_id, application_id, id)
--       父键：V16 uk_appver_user_app_row (user_id, application_id, id) —— 列序完全一致
--       语义：审批绑定的版本必须属于该申请且属于该用户（强于两条二元外键）
--   · FK-C11 (user_id, application_id) → applications(user_id, id)
--       父键：V15 uk_applications_user_row (user_id, id)
--   · approved_by → users(id)（单列可空外键）
--
-- 唯一键：UNIQUE(application_id, content_type, version_no)
--   → 同一申请、同一材料类型、同一版本号只有一条审批记录（防重复审批）
-- 索引：idx_user_status (user_id, status) —— 规格 idx_user_status
--
-- status 五值严格取自冻结规格（不得扩值）：
--   drafted / reviewed / approved / voided / consumed
--   （当前实现只使用 approved/voided/consumed，见 E.6-C；drafted/reviewed 保留合法取值）
--
-- 未裁决项（不擅自补充）：FK 的 ON DELETE 行为（全局 G-01）→ 使用默认 RESTRICT。
-- 执行前置：V16 已建；数据库已备份。本文件未执行。
-- ============================================================================

CREATE TABLE approvals (
    id                      BIGINT       NOT NULL AUTO_INCREMENT,
    user_id                 BIGINT       NOT NULL,
    application_id          BIGINT       NOT NULL,
    application_version_id  BIGINT       NOT NULL,
    content_type            ENUM('resume','cover','greeting','reply') NOT NULL,
    content_hash            CHAR(64)     CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    version_no              INT          NOT NULL,
    status                  ENUM('drafted','reviewed','approved','voided','consumed') NOT NULL,
    approved_at             DATETIME     NULL,
    approved_by             BIGINT       NULL,
    consumed_at             DATETIME     NULL,
    expires_at              DATETIME     NULL,
    created_at              DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP,
    PRIMARY KEY (id),
    UNIQUE KEY uk_approvals_app_type_no (application_id, content_type, version_no),
    KEY idx_user_status (user_id, status),
    CONSTRAINT fk_approvals_user_app_version
        FOREIGN KEY (user_id, application_id, application_version_id)
        REFERENCES application_versions (user_id, application_id, id),
    CONSTRAINT fk_approvals_user_app
        FOREIGN KEY (user_id, application_id) REFERENCES applications (user_id, id),
    CONSTRAINT fk_approvals_approved_by
        FOREIGN KEY (approved_by) REFERENCES users (id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;
