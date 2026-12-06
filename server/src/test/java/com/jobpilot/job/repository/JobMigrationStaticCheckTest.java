package com.jobpilot.job.repository;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * 职位模块迁移静态核验（E.3-B）。
 *
 * <p>无 MySQL 时无法实机验证 DDL，但可以静态断言 V7/V8 与冻结设计一致：
 * 状态枚举三值、去重唯一键、软删除列、provenance 生成列唯一索引、
 * `changed_by` 的**有意缺席**（Q-14 待决）等。防止约束在后续编辑中悄悄丢失。
 */
class JobMigrationStaticCheckTest {

    private static String read(String resource) {
        try (InputStream in = JobMigrationStaticCheckTest.class.getResourceAsStream(resource)) {
            assertThat(in).as("迁移文件必须存在: " + resource).isNotNull();
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        } catch (IOException ex) {
            throw new IllegalStateException(ex);
        }
    }

    private static String normalize(String sql) {
        return sql.replaceAll("--[^\n]*", " ").replaceAll("\\s+", " ").toLowerCase();
    }

    @Test
    @DisplayName("V7：jobs 列、lifecycle_status 三值 ENUM、去重唯一键、软删除、updated_at 自动维护")
    void v7_jobsSchema() {
        String sql = normalize(read("/db/migration/V7__create_jobs.sql"));

        assertThat(sql).contains("lifecycle_status enum('active', 'closed', 'unknown') not null");
        assertThat(sql).contains("unique key uk_jobs_user_dedupe (user_id, dedupe_key)");
        assertThat(sql).contains("unique key uk_jobs_user_platform_job (user_id, source_platform, source_job_id)");
        assertThat(sql).contains("key idx_user_status (user_id, lifecycle_status)");
        assertThat(sql).contains("key idx_company_normalized (company_normalized)");
        assertThat(sql).contains("deleted_at datetime null");
        assertThat(sql).contains("updated_at datetime not null default current_timestamp on update current_timestamp");
        assertThat(sql).contains("jd_text mediumtext null");
        // D.2 已删除字段禁止再建
        assertThat(sql).doesNotContain("company_id");
        assertThat(sql).doesNotContain("user_edited_fields");
    }

    @Test
    @DisplayName("V8：生成列 current_field + uk_current（同字段仅一条 current）、版本唯一键、双外键")
    void v8_provenanceSchema() {
        String sql = normalize(read("/db/migration/V8__create_job_field_provenance.sql"));

        assertThat(sql).contains("generated always as (if(is_current = 1, field_name, null)) stored");
        assertThat(sql).contains("unique key uk_current (job_id, current_field)");
        assertThat(sql).contains("unique key uk_provenance_job_field_version (job_id, field_name, version_no)");
        assertThat(sql).contains("source_type enum('platform', 'user_edit', 'ai_inferred') not null");
        assertThat(sql).contains("foreign key (user_id) references users (id)");
        assertThat(sql).contains("foreign key (job_id) references jobs (id)");
        // Q-14 待决：本迁移有意不含 changed_by（避免凭空定类型）
        assertThat(sql).doesNotContain("changed_by");
    }

    @Test
    @DisplayName("迁移编号：V1~V8 连续且 V7/V8 均存在（未覆盖历史迁移）")
    void numbering() {
        for (String name : new String[] {
                "/db/migration/V1__create_users.sql",
                "/db/migration/V2__create_user_sessions.sql",
                "/db/migration/V3__create_user_profiles.sql",
                "/db/migration/V4__create_resumes.sql",
                "/db/migration/V5__create_resume_versions.sql",
                "/db/migration/V6__alter_resumes_add_current_version_fk.sql",
                "/db/migration/V7__create_jobs.sql",
                "/db/migration/V8__create_job_field_provenance.sql"}) {
            try (InputStream in = JobMigrationStaticCheckTest.class.getResourceAsStream(name)) {
                assertThat(in).as(name).isNotNull();
            } catch (IOException ex) {
                throw new IllegalStateException(ex);
            }
        }
    }
}
