-- ============================================================================
-- V12: 创建 action_logs 表（E.4-D 交付，仅静态检查，禁止在本阶段执行）
-- ============================================================================
-- 依据：
--   · phase-d-database-design.md §2.17（L475-479）
--   · phase-d-ddl-spec.md §3.15（字段级规格）
--
-- 为什么本阶段需要它：
--   claim_evidence.confirmation_log_id 必须指向一条 action_logs 行
--   （ddl-spec §3.7 FK3），而"用户确认事实"必须先写审计、再建证据、最后改状态
--   （DB L318「顺序不可颠倒」）。没有本表，确认流程无法成立。
--
-- 字段逐项核对（ddl-spec §3.15）：
--   id            BIGINT PK AUTO_INCREMENT          【明确】
--   user_id       BIGINT NOT NULL FK→users(id)      【明确】
--   action        VARCHAR(64) NOT NULL              【候选】取值 claim_confirm/claim_reject/claim_modify
--   entity_type   VARCHAR(32) NOT NULL              【候选】当前仅 'claim'
--   entity_id     BIGINT NOT NULL                   【待决】Q-20 —— 候选 BIGINT：
--                 唯一的具体用法是 DB L305 的 <claim.id>（claims 自增主键）。
--                 若裁决为 VARCHAR（需审计其他业务 ID），改列型即可，代码在
--                 ClaimAuditLog 端口后，不受影响。
--   before_json   JSON NULL                         【候选】
--   after_json    JSON NULL                         【候选】
--   content_hash  CHAR(64) ascii_bin NULL           【候选】（G-T9）
--   ip            VARCHAR(45) NULL                  【候选】（IPv6 最长 45）
--   user_agent    VARCHAR(512) NULL                 【候选】
--   created_at    DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP  【明确】（G-T8）
--
-- 约束（原文明确，L477）：
--   UNIQUE uk_action_logs_user_id (user_id, id)   —— 供 claim_evidence 复合外键引用
--   KEY idx_user_time (user_id, created_at)
--   KEY idx_entity (entity_type, entity_id)
--   FK (user_id) → users(id)
--
-- 应用层规范（DB 无法约束，L479）：禁止记录密码/token/隐私正文。
--   本项目的 JdbcClaimAuditLog 只写业务 ID 与状态，不复制 claim_text 正文。
-- ============================================================================

CREATE TABLE action_logs (
    id              BIGINT       NOT NULL AUTO_INCREMENT,
    user_id         BIGINT       NOT NULL,
    action          VARCHAR(64)  NOT NULL,
    entity_type     VARCHAR(32)  NOT NULL,
    entity_id       BIGINT       NOT NULL,
    before_json     JSON         NULL,
    after_json      JSON         NULL,
    content_hash    CHAR(64)     CHARACTER SET ascii COLLATE ascii_bin NULL,
    ip              VARCHAR(45)  NULL,
    user_agent      VARCHAR(512) NULL,
    created_at      DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP,
    PRIMARY KEY (id),
    UNIQUE KEY uk_action_logs_user_id (user_id, id),
    KEY idx_user_time (user_id, created_at),
    KEY idx_entity (entity_type, entity_id),
    CONSTRAINT fk_action_logs_user FOREIGN KEY (user_id) REFERENCES users (id)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COLLATE = utf8mb4_0900_ai_ci
  COMMENT = 'E.4-D 审计日志（供 claim_evidence.confirmation_log_id 引用；entity_id 类型 Q-20 待决）';
