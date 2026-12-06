package com.jobpilot.match.repository;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * E.4-B 裁决相关迁移的静态核验（Q-15 / FK-1 / FK-2）。
 *
 * <p>没有 MySQL 时无法实机验证约束（BLOCKED），但 DDL 文本可以静态断言。
 * 特别地，这里**显式检查 V9 没有被改动**（仍是 `NOT NULL` 的原始形态），
 * 裁决的落实全部发生在增量迁移 V10/V11 —— 这样"不改历史迁移"的原则可以被机器验证，
 * 而不是靠记忆。
 */
class MatchDecisionMigrationStaticCheckTest {

    private static String read(String resource) {
        try (InputStream in = MatchDecisionMigrationStaticCheckTest.class.getResourceAsStream(resource)) {
            assertThat(in).as("迁移文件必须存在于 classpath: " + resource).isNotNull();
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        } catch (IOException ex) {
            throw new IllegalStateException(ex);
        }
    }

    private static String normalize(String sql) {
        return sql.replaceAll("--[^\n]*", " ").replaceAll("\\s+", " ").toLowerCase();
    }

    // ------------------------------------------------------------------
    // V9 未被改动（历史迁移保护）
    // ------------------------------------------------------------------

    @Test
    @DisplayName("V9 仍是原始形态：score_total NOT NULL、单列外键（裁决通过增量迁移落实）")
    void v9IsUntouched() {
        String sql = normalize(read("/db/migration/V9__create_job_matches.sql"));

        assertThat(sql).contains("score_total decimal(6,3) not null");
        assertThat(sql).contains("foreign key (resume_version_id) references resume_versions (id)");
        assertThat(sql).doesNotContain("resume_id bigint");
    }

    // ------------------------------------------------------------------
    // V10：jobs 的 (user_id, id) 唯一键
    // ------------------------------------------------------------------

    @Test
    @DisplayName("V10：为 jobs 增加 UNIQUE(user_id, id)（FK-2 的父表前提），且不改 V7")
    void v10AddsJobsUserUniqueKey() {
        String sql = normalize(read("/db/migration/V10__alter_jobs_add_user_id_unique.sql"));

        assertThat(sql).contains("alter table jobs");
        assertThat(sql).contains("add unique key uk_jobs_user_id (user_id, id)");
        // 只加键，不动列/数据
        assertThat(sql).doesNotContain("drop ");
        assertThat(sql).doesNotContain("drop column");
    }

    // ------------------------------------------------------------------
    // V11：Q-15 + FK-1 + FK-2
    // ------------------------------------------------------------------

    @Test
    @DisplayName("V11：Q-15 分数改为可空，CHECK 为 'NULL 或 0..100'")
    void v11MakesScoreNullable() {
        String sql = normalize(read("/db/migration/V11__alter_job_matches_decisions.sql"));

        assertThat(sql).contains("modify column score_total decimal(6,3) null");
        assertThat(sql).contains("drop check ck_matches_score_total");
        assertThat(sql).contains(
                "check (score_total is null or (score_total >= 0 and score_total <= 100))");
        // 不允许残留"只允许非空"的旧约束
        assertThat(sql).doesNotContain("check (score_total >= 0 and score_total <= 100))");
    }

    @Test
    @DisplayName("V11：FK-1 新增 resume_id 并建立两层复合外键（用户 → 简历 → 版本）")
    void v11AddsResumeOwnership() {
        String sql = normalize(read("/db/migration/V11__alter_job_matches_decisions.sql"));

        assertThat(sql).contains("add column resume_id bigint not null");
        assertThat(sql).contains(
                "foreign key (user_id, resume_id) references resumes (user_id, id)");
        assertThat(sql).contains(
                "foreign key (user_id, resume_id, resume_version_id) "
                        + "references resume_versions (user_id, resume_id, id)");
        // 旧单列外键必须先删掉，避免两套归属规则并存
        assertThat(sql).contains("drop foreign key fk_matches_resume_version");
    }

    @Test
    @DisplayName("V11：FK-2 职位外键升级为 (user_id, job_id) → jobs(user_id, id)")
    void v11AddsJobOwnership() {
        String sql = normalize(read("/db/migration/V11__alter_job_matches_decisions.sql"));

        assertThat(sql).contains("drop foreign key fk_matches_job");
        assertThat(sql).contains("foreign key (user_id, job_id) references jobs (user_id, id)");
    }

    @Test
    @DisplayName("所有新迁移：无级联删除、无外键检查绕过")
    void noCascadeOrChecksBypass() {
        for (String resource : new String[] {
                "/db/migration/V10__alter_jobs_add_user_id_unique.sql",
                "/db/migration/V11__alter_job_matches_decisions.sql"}) {
            String sql = normalize(read(resource));
            assertThat(sql).as(resource).doesNotContain("on delete cascade");
            assertThat(sql).as(resource).doesNotContain("on delete set null");
            assertThat(sql).as(resource).doesNotContain("foreign_key_checks");
        }
    }

    @Test
    @DisplayName("两个新迁移均显式声明未执行（防止被误当作已应用）")
    void filesDeclareNotExecuted() {
        assertThat(read("/db/migration/V10__alter_jobs_add_user_id_unique.sql")).contains("未执行");
        assertThat(read("/db/migration/V11__alter_job_matches_decisions.sql")).contains("未执行");
    }
}
