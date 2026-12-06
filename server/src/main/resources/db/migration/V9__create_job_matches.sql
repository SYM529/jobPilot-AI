-- =============================================================================
-- V9__create_job_matches.sql
-- E.4-A：匹配结果表（依据 phase-d-database-design.md §2.11 与 ddl-spec §3.11）
--
-- 【状态】只生成，**未执行**。ddl-spec 将该表标记为"阻断"（两项待决），
--        本文件的两处取值是**候选实现**，执行前必须人工裁决：
--          · Q-15 score_total 的精度/范围 → 暂定 DECIMAL(6,3)（0.000–999.999，
--            可容纳 0–100 的三位小数总分）
--          · Q-16 verdict 的取值集合 → 暂定 5 值，与 MatchVerdict 一致
--        CHECK 约束把候选值固化在数据库层：一旦裁决改变取值，需先改本文件再执行。
--
-- 【约束】唯一键 5 列（含 model_version / weight_config_version）——
--        换算法或换权重产生新行，历史结果不被覆盖（DB §2.11 L380）。
--        外键均为**单列**（ddl-spec §3.11 L479 明确），不加级联删除：
--        匹配是历史记录，随职位/版本一起被删除会造成历史丢失。
-- =============================================================================

CREATE TABLE job_matches (
    id                    BIGINT       NOT NULL AUTO_INCREMENT,
    user_id               BIGINT       NOT NULL,
    job_id                BIGINT       NOT NULL,
    resume_version_id     BIGINT       NOT NULL,
    score_total           DECIMAL(6,3) NOT NULL,
    dim_scores            JSON         NULL,
    verdict               VARCHAR(32)  NOT NULL,
    reasons               JSON         NULL,
    gaps                  JSON         NULL,
    hard_gates            JSON         NULL,
    model_version         VARCHAR(64)  NOT NULL,
    weight_config_version VARCHAR(64)  NOT NULL,
    created_at            DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP,
    PRIMARY KEY (id),
    UNIQUE KEY uk_matches_user_job_version_model_weight
        (user_id, job_id, resume_version_id, model_version, weight_config_version),
    KEY idx_user_job (user_id, job_id),
    KEY idx_verdict (verdict),
    CONSTRAINT fk_matches_user FOREIGN KEY (user_id) REFERENCES users (id),
    CONSTRAINT fk_matches_job FOREIGN KEY (job_id) REFERENCES jobs (id),
    CONSTRAINT fk_matches_resume_version
        FOREIGN KEY (resume_version_id) REFERENCES resume_versions (id),
    CONSTRAINT ck_matches_score_total CHECK (score_total >= 0 AND score_total <= 100),
    CONSTRAINT ck_matches_verdict CHECK (verdict IN (
        'matched', 'partially_matched', 'not_matched',
        'insufficient_evidence', 'conflicting_evidence'))
) ENGINE = InnoDB
  DEFAULT CHARSET = utf8mb4
  COLLATE = utf8mb4_0900_ai_ci
  COMMENT = 'E.4-A 匹配结果（Q-15/Q-16 候选取值，执行前需裁决）';
