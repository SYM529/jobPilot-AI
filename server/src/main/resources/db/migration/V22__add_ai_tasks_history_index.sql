-- ============================================================================
-- V22: ai_tasks 历史查询索引
-- ============================================================================
-- 抽取历史/统计按 (user_id, task_type) 过滤并按 id 倒序读取；
-- V21 的 idx_ai_tasks_user_status (user_id, status) 不含 task_type/id 顺序，
-- 无法直接满足该查询（会先按 user 过滤再 filesort）。
--
-- 本迁移只新增索引，不改表结构、不改状态机与重试语义。
-- 查询入口：JdbcAiTaskRepository#listByUserIdAndType。
-- ============================================================================

CREATE INDEX idx_ai_tasks_user_type_id ON ai_tasks (user_id, task_type, id);
