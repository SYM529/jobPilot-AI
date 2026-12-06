-- V15: applications（投递，E.6-A）
-- 冻结依据：phase-d-database-design.md §2.12（L383-388）/ phase-d-ddl-spec.md §3.12。
-- 本迁移只落地 ddl-spec 中状态【明确】与【候选】（NULL 语义按原文）的字段；
-- 不含 content_hash（D.2 已删除，唯一真相源在 application_versions.content_hash —— 禁止再建）。
-- application_versions / generation_claim_refs 迁移因 Q-17（cause 取值待决）/ Q-18（FK 形式待决）
-- 被停止，见 E.6-A 报告"冻结设计缺口"。
-- 本迁移不执行（Flyway 不运行），等待数据库环境授权。

CREATE TABLE applications (
    id               BIGINT       NOT NULL AUTO_INCREMENT,
    user_id          BIGINT       NOT NULL,
    job_id           BIGINT       NOT NULL,
    resume_version_id BIGINT      NULL,
    status           ENUM('drafted','reviewed','approved','user_action_required',
                          'completed','failed','withdrawn') NOT NULL,
    applied_at       DATETIME     NULL,
    source           ENUM('manual','user_reported') NOT NULL,
    completion_source ENUM('user_reported','platform_verified') NULL,
    completion_note  TEXT         NULL,
    failure_reason   VARCHAR(512) NULL,
    notes            TEXT         NULL,
    created_at       DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at       DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP
                                  ON UPDATE CURRENT_TIMESTAMP,
    deleted_at       DATETIME     NULL,
    PRIMARY KEY (id),
    UNIQUE KEY uk_applications_user_job (user_id, job_id),
    UNIQUE KEY uk_applications_user_row (user_id, id),
    KEY idx_user_status (user_id, status),
    KEY idx_applied_at (applied_at),
    CONSTRAINT fk_applications_user FOREIGN KEY (user_id) REFERENCES users (id),
    CONSTRAINT fk_applications_job FOREIGN KEY (job_id) REFERENCES jobs (id),
    CONSTRAINT fk_applications_resume_version
        FOREIGN KEY (resume_version_id) REFERENCES resume_versions (id)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COLLATE = utf8mb4_0900_ai_ci
  COMMENT = 'E.6-A 投递记录（同一用户同一岗位仅一条：uk_applications_user_job）';
