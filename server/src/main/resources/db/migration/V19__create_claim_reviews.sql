-- ============================================================================
-- V19: claim_review_tasks / claim_review_records（E.20-G 落地，静态交付，
--      禁止在本阶段执行）
-- ============================================================================
-- 依据：docs/reports/E.20-F-R2-v19-final-ddl-and-rulings.md §五（已审查定稿）。
-- 已批准裁决：
--   · D-1：不增加 trigger_claim 快照列（E.20-E"当前版本"口径为查询时实时计算，
--     不落库、不产生第二套状态）。
--   · D-2：records 带 revision（对应"提交后"任务 revision，首次=1，严格递增）。
--   · D-3：appendRecord 端口已删除（E.20-F-S），submit 是唯一历史写入口——
--     records 表因此只增不改，无 UPDATE/DELETE 路径。
--   · U-5：方案 A，无幂等键；重复提交 = 追加新记录（revision 递增）。
--
-- 生成列（MySQL 8.4 STORED，非 PostgreSQL 部分索引语法）：
--   active_family = IF(status='pending', claim_family_id, NULL)
--   → 唯一索引 uk_review_active (user_id, active_family, application_version_id)
--   MySQL 唯一索引对 NULL 互不冲突：reviewed/needs_update 行该列为 NULL，
--   不占唯一名额；状态变更即自动释放名额（无需任何清理动作）。
--   并发插入相同 (user, family, version) 的 pending → 第二条 1062 → 409 12。
--
-- 复合外键（租户隔离，与 V15/V16/V18 同模式；父键均实测存在于 V13/V15/V16）：
--   fk_review_user_app            (user_id, application_id)
--                                 → applications(user_id, id)                [V15 uk_applications_user_row]
--   fk_review_user_app_version    (user_id, application_id, application_version_id)
--                                 → application_versions(user_id, application_id, id)
--                                                                            [V16 uk_appver_user_app_row，V18 同款]
--   fk_review_user_claim          (user_id, referenced_claim_id)
--                                 → claims(user_id, claim_id)                [V13 uk_claims_user_claim]
--   fk_review_user_claim_family   (user_id, referenced_claim_id, claim_family_id)
--                                 → claims(user_id, claim_id, claim_family_id) [V13 uk_claims_user_claim_family]
--                                 —— 库级强制"claimId 必须属于声明的 family"
--   fk_review_reviewed_by         reviewed_by → users(id)（可空，V18 approved_by 同款）
--   fk_record_user_task           (user_id, task_id)
--                                 → claim_review_tasks(user_id, id)          [本迁移 uk_review_user_row]
--                                 —— 记录只能引用同一用户的任务（防跨用户引用）
--   fk_record_reviewed_by         reviewed_by → users(id)
--
-- FK 的 ON DELETE 行为：沿用全局 G-01 未裁决项 → 默认 RESTRICT。
-- 执行前置：V1–V18 已执行；数据库已备份。本文件仅静态交付，未执行。
-- ============================================================================

CREATE TABLE claim_review_tasks (
    id                          BIGINT       NOT NULL AUTO_INCREMENT,
    user_id                     BIGINT       NOT NULL,
    claim_family_id             VARCHAR(64)  CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    referenced_claim_id         VARCHAR(64)  CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    referenced_claim_version_no INT          NOT NULL,
    application_id              BIGINT       NOT NULL,
    application_version_id      BIGINT       NOT NULL,
    material_version_no         INT          NOT NULL,
    status                      ENUM('pending','reviewed','needs_update')
                                             NOT NULL DEFAULT 'pending',
    note                        VARCHAR(1000) NULL,
    reviewed_by                 BIGINT       NULL,
    reviewed_at                 DATETIME     NULL,
    revision                    INT          NOT NULL DEFAULT 0,
    created_at                  DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at                  DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP
                                             ON UPDATE CURRENT_TIMESTAMP,
    active_family               VARCHAR(64)  CHARACTER SET ascii COLLATE ascii_bin
                                GENERATED ALWAYS AS (
                                    IF(status = 'pending', claim_family_id, NULL)) STORED,
    PRIMARY KEY (id),
    UNIQUE KEY uk_review_user_row (user_id, id),
    UNIQUE KEY uk_review_active (user_id, active_family, application_version_id),
    KEY idx_user_status (user_id, status),
    KEY idx_user_family (user_id, claim_family_id),
    CONSTRAINT fk_review_user_app
        FOREIGN KEY (user_id, application_id)
        REFERENCES applications (user_id, id),
    CONSTRAINT fk_review_user_app_version
        FOREIGN KEY (user_id, application_id, application_version_id)
        REFERENCES application_versions (user_id, application_id, id),
    CONSTRAINT fk_review_user_claim
        FOREIGN KEY (user_id, referenced_claim_id)
        REFERENCES claims (user_id, claim_id),
    CONSTRAINT fk_review_user_claim_family
        FOREIGN KEY (user_id, referenced_claim_id, claim_family_id)
        REFERENCES claims (user_id, claim_id, claim_family_id),
    CONSTRAINT fk_review_reviewed_by
        FOREIGN KEY (reviewed_by) REFERENCES users (id),
    CONSTRAINT chk_review_revision_nonneg CHECK (revision >= 0)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

CREATE TABLE claim_review_records (
    id           BIGINT        NOT NULL AUTO_INCREMENT,
    user_id      BIGINT        NOT NULL,
    task_id      BIGINT        NOT NULL,
    revision     INT           NOT NULL,
    status       ENUM('reviewed','needs_update') NOT NULL,
    note         VARCHAR(1000) NULL,
    reviewed_by  BIGINT        NOT NULL,
    created_at   DATETIME      NOT NULL DEFAULT CURRENT_TIMESTAMP,
    PRIMARY KEY (id),
    UNIQUE KEY uk_record_task_revision (task_id, revision),
    KEY idx_record_task (task_id, id),
    CONSTRAINT fk_record_user_task
        FOREIGN KEY (user_id, task_id)
        REFERENCES claim_review_tasks (user_id, id),
    CONSTRAINT fk_record_reviewed_by
        FOREIGN KEY (reviewed_by) REFERENCES users (id),
    CONSTRAINT chk_record_revision_positive CHECK (revision >= 1)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;
