-- ============================================================================
-- V24: 工作台"最新一次匹配"统计索引
-- ============================================================================
-- HIGH_MATCH_JOB_COUNT_SQL 按 (user_id, job_id) 分组取每个职位最新一条匹配
-- （窗口函数 PARTITION BY job_id ORDER BY id DESC）。V9 的 idx_user_job 只覆盖
-- (user_id, job_id)，不含 id，排序阶段需回表。本索引覆盖三列，可顺序读取。
-- 不改表结构、不改数据、不改语义。
-- 查询入口：JdbcDashboardRepository#HIGH_MATCH_JOB_COUNT_SQL。
-- ============================================================================

CREATE INDEX idx_matches_user_job_id ON job_matches (user_id, job_id, id);
