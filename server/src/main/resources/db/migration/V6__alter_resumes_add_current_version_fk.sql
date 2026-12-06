-- ============================================================================
-- V6: resumes.current_version_id 复合外键（E.3-A1 交付，仅静态检查，禁止执行）
-- ============================================================================
-- 依据：E.3-A1 正式裁决 U-3（建立 current_version_id 外键，且必须保证
--       "简历只能指向属于自身的版本"）。
--
-- 为什么必须是复合外键而不是单列外键：
--   单列 FK (current_version_id) → resume_versions(id) 只能保证"版本存在"，
--   无法阻止"简历 A 指向简历 B 的版本"（甚至可能指向其他用户的版本）。
--   本约束把三列一起纳入：
--       resumes(user_id,        id,        current_version_id)
--         → resume_versions(user_id, resume_id, id)
--   语义 = 同一用户 ∧ 该版本属于本简历。跨用户/跨简历引用在数据库层不可能成立。
--   被引用索引：V5 的 uk_versions_user_resume_id (user_id, resume_id, id)。
--
-- 循环依赖与顺序（必须按 V4 → V5 → V6 执行）：
--   1) V4 建 resumes（含 current_version_id 列，但**不建**该外键）；
--   2) V5 建 resume_versions（外键引用 resumes(user_id, id)）；
--   3) V6 用 ALTER TABLE 补 resumes 的外键——此时两表均已存在，无循环依赖。
--   未采用 SET FOREIGN_KEY_CHECKS=0 等绕过手段（禁止）。
--
-- 删除/更新行为：
--   ON DELETE RESTRICT / ON UPDATE RESTRICT（显式写出，不依赖默认）：
--   · 不级联删除——历史版本不会因父行变化而丢失；
--   · 需要删除版本时必须先由业务把 current_version_id 置空（本期无删除端点）。
--   · current_version_id 为 NULL（解析失败/尚无版本）时外键不参与校验（MySQL 语义），
--     这正是"允许尚无当前版本"的实现方式。
--
-- 跨用户风险：FK 的 user_id 列与 resumes.user_id 相同值参与匹配，
--   指向他人版本必然违反约束（user_id 不同 → 无匹配行）。
-- ============================================================================

ALTER TABLE resumes
  ADD CONSTRAINT fk_resumes_current_version
    FOREIGN KEY (user_id, id, current_version_id)
    REFERENCES resume_versions (user_id, resume_id, id)
    ON DELETE RESTRICT
    ON UPDATE RESTRICT;
