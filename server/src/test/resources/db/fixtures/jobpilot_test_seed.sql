-- =============================================================================
-- E.7-F-D 测试夹具（jobpilot_test 专用）
--
-- 【落点约束】只允许在 `jobpilot_test` 执行。脚本内不写 CREATE/DROP DATABASE，
--        也不写 USE；由调用方保证连接已指向 jobpilot_test。严禁在主库 jobpilot 执行。
--
-- 【为什么需要】JdbcClaimRepositoryTest / JdbcJobMatchRepositoryTest 用**固定 id** 断言：
--        user 7 / 8、job 5 / 6、resume 1 / 42、resume_version 11 / 12。
--        这些 id 是原用例写定时就假定的"已备好测试数据"前提，不是业务规则。
--        在全新迁移出来的空库上，这些外键父行不存在，14 个用例会全部因
--        fk_claims_user / fk_matches_job 等外键失败——那是缺夹具，不是代码缺陷。
--
-- 【幂等】重复执行不修改已有行（先清理固定 id 与夹具用户的冲突行，再重新插入）。
-- 【全新库兼容】CI / 全新迁移的 jobpilot_test 上，其他测试会以自增 id 先占用
--         resume id=1 等固定 id；此时 `ON DUPLICATE KEY UPDATE id=id` 会变成空操作，
--         (user_id=7, resume_id=1) 不存在 → fk_versions_resume 外键失败。
--         因此这里在关闭外键检查的会话内先清掉冲突行（仅测试库夹具，不影响业务库）。
-- 【不影响主库】本文件不被任何生产代码引用，只由两个测试类的 @BeforeAll 加载。
-- =============================================================================

SET FOREIGN_KEY_CHECKS = 0;
DELETE FROM job_matches WHERE user_id IN (7, 8) OR job_id IN (5, 6);
DELETE FROM claim_evidence WHERE user_id IN (7, 8);
DELETE FROM claims WHERE user_id IN (7, 8);
DELETE FROM resume_versions WHERE user_id IN (7, 8) OR id IN (11, 12, 13) OR resume_id IN (1, 42);
DELETE FROM resumes WHERE user_id IN (7, 8) OR id IN (1, 42);
DELETE FROM jobs WHERE user_id IN (7, 8) OR id IN (5, 6);
DELETE FROM users WHERE id IN (7, 8);
SET FOREIGN_KEY_CHECKS = 1;

-- 用户：7 为被测主体，8 为"他人"（跨用户不可见断言用）
INSERT INTO users (id, email, password_hash, display_name, status, created_at) VALUES
    (7, 'fixture-user-7@example.test',
     '$argon2id$v=19$m=19456,t=2,p=1$fixture7$hash', 'fixture-7', 'active', NOW()),
    (8, 'fixture-user-8@example.test',
     '$argon2id$v=19$m=19456,t=2,p=1$fixture8$hash', 'fixture-8', 'active', NOW())
ON DUPLICATE KEY UPDATE id = id;

-- 简历：1 与 42 都属于 user 7（fk_matches_resume 要求 (user_id, resume_id) 成对存在）
INSERT INTO resumes
    (id, user_id, title, original_file_key, file_type, file_sha256, parse_status,
     current_version_id, created_at)
VALUES
    (1, 7, 'fixture-resume-1', 'fixtures/7/resume-1.pdf', 'pdf',
     REPEAT('a', 64), 'succeeded', NULL, NOW()),
    (42, 7, 'fixture-resume-42', 'fixtures/7/resume-42.pdf', 'pdf',
     REPEAT('b', 64), 'succeeded', NULL, NOW())
ON DUPLICATE KEY UPDATE id = id;

-- 简历版本：11 / 12 属于 (user 7, resume 1)；13 属于 (user 7, resume 42)。
-- fk_evidence_resume_version / fk_matches_resume_version 都要求 (user_id, resume_id,
-- resume_version_id) 三者成对存在——所以"简历 42 + 版本 11"在 V11 之后是不可能的组合，
-- resumeIdIsPersisted 用例必须用简历 42 自己的版本（13）。
INSERT INTO resume_versions
    (id, user_id, resume_id, version_no, content_json, source, content_hash, created_at)
VALUES
    (11, 7, 1, 1, '{"sections":[]}', 'parse', REPEAT('c', 64), NOW()),
    (12, 7, 1, 2, '{"sections":[]}', 'user_edit', REPEAT('d', 64), NOW()),
    (13, 7, 42, 1, '{"sections":[]}', 'parse', REPEAT('1', 64), NOW())
ON DUPLICATE KEY UPDATE id = id;

-- 职位：5 / 6 都属于 user 7（fk_matches_job 要求 (user_id, job_id) 成对存在）
INSERT INTO jobs
    (id, user_id, source_platform, source_job_id, canonical_url, dedupe_key, raw_payload,
     title, company, company_normalized, location, salary_text, jd_text, jd_text_hash,
     lifecycle_status, first_seen, last_seen, source_url, created_at)
VALUES
    (5, 7, 'manual', NULL, 'https://example.test/jobs/5', 'fixture-dedupe-5', NULL,
     'Fixture Job 5', 'Fixture Co', 'fixture co', 'Remote', NULL, 'fixture jd 5',
     REPEAT('e', 64), 'active', NOW(), NOW(), 'https://example.test/jobs/5', NOW()),
    (6, 7, 'manual', NULL, 'https://example.test/jobs/6', 'fixture-dedupe-6', NULL,
     'Fixture Job 6', 'Fixture Co', 'fixture co', 'Remote', NULL, 'fixture jd 6',
     REPEAT('f', 64), 'active', NOW(), NOW(), 'https://example.test/jobs/6', NOW())
ON DUPLICATE KEY UPDATE id = id;
