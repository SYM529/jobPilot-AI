-- =============================================================================
-- V11__alter_job_matches_decisions.sql
-- E.4-B 正式裁决落实：Q-15（score_total 可空）+ FK-1（简历版本归属）+ FK-2（职位归属）
--
-- 【前置】V9 已建 job_matches（单列外键、score_total NOT NULL）。
--        V9 属"已生成的历史迁移"，**不修改**；本文件以增量方式落实裁决。
--        依赖 V10 已在 jobs 上建立 UNIQUE(user_id, id)。
--
-- 【本次三处变更】
--   1) Q-15：score_total 改为可空，CHECK 改为"NULL 或 0..100"；
--      NULL = 没有任何可评估要求（分数无法计算），绝不用 0/100 代替。
--   2) FK-1：新增 resume_id 列，并建立复合外键
--        (user_id, resume_id)                → resumes(user_id, id)
--        (user_id, resume_id, resume_version_id) → resume_versions(user_id, resume_id, id)
--      一次保证"简历属于该用户"且"版本属于该简历"。
--   3) FK-2：把职位外键升级为 (user_id, job_id) → jobs(user_id, id)。
--
-- 【为什么必须先加列】裁决要求三列归属（user_id/resume_id/resume_version_id），
--        而 V9 的 job_matches 只有 resume_version_id。缺 resume_id 时，
--        数据库层无法判断"这个版本属于哪份简历"。
--
-- 【表为空】V9 从未执行，job_matches 无数据，因此 ADD COLUMN ... NOT NULL 安全。
--        （若将来在已有数据的环境执行，须先回填 resume_id 再改 NOT NULL。）
--
-- 【删除语义】全部 RESTRICT（默认），不加 ON DELETE CASCADE：
--        匹配是历史记录，不随职位/版本删除而消失。
--
-- 【状态】只生成，**未执行**；执行前需通过静态核验（MatchDecisionMigrationStaticCheckTest）。
--
-- 【E.7-F-R1 修正】首次执行时本文件失败（Error 1061 Duplicate key name
--        'fk_matches_resume_version'）。原因：MySQL 的 DROP FOREIGN KEY **只删除
--        约束，不删除 InnoDB 为其自动创建的同名索引**；随后用同一名字重建外键时，
--        InnoDB 会尝试创建同名索引 → 撞上残留索引 → 1061。
--        修正方式：在每处 DROP FOREIGN KEY 之后、ADD CONSTRAINT 之前，显式
--        DROP INDEX 同名索引（fk_matches_resume_version / fk_matches_job）。
--        该文件此前从未在任何环境成功执行过，故修正不构成对已发布迁移的篡改。
-- =============================================================================

-- 1) Q-15：分数可空 ---------------------------------------------------------
ALTER TABLE job_matches
    MODIFY COLUMN score_total DECIMAL(6,3) NULL COMMENT '可空：NULL 表示无可评估要求，分数无法计算';

ALTER TABLE job_matches
    DROP CHECK ck_matches_score_total;

ALTER TABLE job_matches
    ADD CONSTRAINT ck_matches_score_total
        CHECK (score_total IS NULL OR (score_total >= 0 AND score_total <= 100));

-- 2) FK-1：简历归属 ---------------------------------------------------------
ALTER TABLE job_matches
    ADD COLUMN resume_id BIGINT NOT NULL AFTER job_id;

ALTER TABLE job_matches
    ADD KEY idx_user_resume (user_id, resume_id);

-- 旧的单列外键不再足以表达归属，先删除再建复合外键
ALTER TABLE job_matches
    DROP FOREIGN KEY fk_matches_resume_version;

-- 【E.7-F-R1】DROP FOREIGN KEY 不删索引，残留同名索引会导致后面的
-- ADD CONSTRAINT fk_matches_resume_version 报 Error 1061，此处必须显式删除。
ALTER TABLE job_matches
    DROP INDEX fk_matches_resume_version;

ALTER TABLE job_matches
    ADD CONSTRAINT fk_matches_resume
        FOREIGN KEY (user_id, resume_id) REFERENCES resumes (user_id, id);

ALTER TABLE job_matches
    ADD CONSTRAINT fk_matches_resume_version
        FOREIGN KEY (user_id, resume_id, resume_version_id)
        REFERENCES resume_versions (user_id, resume_id, id);

-- 3) FK-2：职位归属（依赖 V10 的 uk_jobs_user_id） --------------------------
ALTER TABLE job_matches
    DROP FOREIGN KEY fk_matches_job;

-- 【E.7-F-R1】同上：残留索引 fk_matches_job (job_id) 会让下面的
-- ADD CONSTRAINT fk_matches_job 报 Error 1061，必须显式删除。
ALTER TABLE job_matches
    DROP INDEX fk_matches_job;

ALTER TABLE job_matches
    ADD CONSTRAINT fk_matches_job
        FOREIGN KEY (user_id, job_id) REFERENCES jobs (user_id, id);

ALTER TABLE job_matches
    COMMENT = 'E.4-B 裁决落实：score_total 可空(Q-15)，简历/职位复合外键(FK-1/FK-2)';
