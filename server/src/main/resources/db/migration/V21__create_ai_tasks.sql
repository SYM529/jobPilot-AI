-- ============================================================================
-- V21: ai_tasks（MVP #13 基础异步任务）
-- ============================================================================
-- 依据：docs/phase-d/phase-d-ddl-spec.md §3.16；docs/phase-d/phase-d-system-architecture.md §7
--
-- 待决项候选裁决（实现期，登记待用户最终确认）：
--   · Q-21 task_type 取值集：原设计只写字段名、无取值。本实现取 VARCHAR(64)，
--     当前唯一业务取值 'fact_extraction'（AiTaskType.FACT_EXTRACTION）。
--     后续新增任务类型只需增加枚举值，不需要改列类型。
--   · Q-40 status 默认值：原文未写；DB 示例 SQL 显式赋 'queued'，此处采用 'queued'。
--   · Q-22 version 乐观锁列：不建列。租约用 lease_generation（原文明确）表达代次，
--     不引入第二套乐观锁语义。
--
-- 状态机与重试边界不在 DB 层（设计明确 DB 无 CHECK，由应用层条件 UPDATE 保证）：
--   · retry_count 0..3；第 4 次失败不得再排队；
--   · queued 领取需满足 (next_retry_at IS NULL OR next_retry_at <= NOW())；
--   · running 的异常结局统一走租约过期回收（lease_until）。
-- ============================================================================

CREATE TABLE ai_tasks (
    id                BIGINT       NOT NULL AUTO_INCREMENT,
    user_id           BIGINT       NOT NULL,
    task_type         VARCHAR(64)  NOT NULL,
    status            ENUM('queued','running','completed','completed_with_errors','failed','interrupted')
                                   NOT NULL DEFAULT 'queued',
    idempotency_key   VARCHAR(128) NOT NULL,
    payload_json      JSON         NULL,
    result_json       JSON         NULL,
    retry_count       INT          NOT NULL DEFAULT 0,
    error_code        VARCHAR(64)  NULL,
    started_at        DATETIME     NULL,
    finished_at       DATETIME     NULL,
    locked_by         VARCHAR(64)  NULL,
    lease_until       DATETIME     NULL,
    lease_generation  BIGINT       NOT NULL DEFAULT 0,
    next_retry_at     DATETIME     NULL,
    created_at        DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP,
    PRIMARY KEY (id),
    UNIQUE KEY uk_ai_tasks_user_idempotency (user_id, idempotency_key),
    KEY idx_ai_tasks_user_status (user_id, status),
    KEY idx_ai_tasks_lease (lease_until),
    KEY idx_ai_tasks_retry (next_retry_at),
    CONSTRAINT fk_ai_tasks_user FOREIGN KEY (user_id) REFERENCES users (id)
) ENGINE = InnoDB
  DEFAULT CHARSET = utf8mb4
  COLLATE = utf8mb4_0900_ai_ci;
