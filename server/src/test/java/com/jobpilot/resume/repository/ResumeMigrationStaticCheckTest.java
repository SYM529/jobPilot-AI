package com.jobpilot.resume.repository;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * 迁移文件静态核验（E.3-A1 U-2/U-3/U-4）。
 *
 * <p>无 MySQL 时数据库约束无法实机验证（BLOCKED），但<b>DDL 文本本身</b>可以静态断言：
 * 检查 V4/V5/V6 是否真的包含已批准的状态 CHECK、复合外键、自动 updated_at，
 * 以及是否出现被禁止的级联删除/外键检查绕过。这是一层"不会因疏忽而丢失约束"的守卫。
 */
class ResumeMigrationStaticCheckTest {

    private static String read(String resource) {
        try (InputStream in = ResumeMigrationStaticCheckTest.class.getResourceAsStream(resource)) {
            assertThat(in).as("迁移文件必须存在于 classpath: " + resource).isNotNull();
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        } catch (IOException ex) {
            throw new IllegalStateException(ex);
        }
    }

    private static String normalize(String sql) {
        return sql.replaceAll("--[^\n]*", " ")      // 去掉注释，避免注释命中
                .replaceAll("\\s+", " ")
                .toLowerCase();
    }

    @Test
    @DisplayName("V4：parse_status 为 VARCHAR(16) 且 CHECK 仅允许三个已批准值（U-2）")
    void v4_parseStatusCheck() {
        String sql = normalize(read("/db/migration/V4__create_resumes.sql"));

        assertThat(sql).contains("parse_status varchar(16) not null");
        assertThat(sql).contains("check (parse_status in ('pending', 'succeeded', 'failed'))");
        // 不允许出现第四个值或"parsing"之类的中间态
        assertThat(sql).doesNotContain("'parsing'");
    }

    @Test
    @DisplayName("V4：updated_at 由数据库自动维护（DEFAULT + ON UPDATE），非应用层传值（U-4）")
    void v4_updatedAtAutoMaintained() {
        String sql = normalize(read("/db/migration/V4__create_resumes.sql"));

        assertThat(sql).contains("updated_at datetime not null default current_timestamp on update current_timestamp");
        // created_at 保持既有风格（应用/数据库显式写入），不擅自改成自动列
        assertThat(sql).contains("created_at datetime not null");
        assertThat(sql).doesNotContain("created_at datetime not null default");
    }

    @Test
    @DisplayName("V4：唯一键与索引与 DDL-spec §3.4 一致；未建 current_version 外键（留给 V6）")
    void v4_keysAndDeferredFk() {
        String sql = normalize(read("/db/migration/V4__create_resumes.sql"));

        assertThat(sql).contains("unique key uk_resumes_user_sha (user_id, file_sha256)");
        assertThat(sql).contains("unique key uk_resumes_user_id (user_id, id)");
        assertThat(sql).contains("key idx_user (user_id)");
        assertThat(sql).contains("key idx_parse_status (parse_status)");
        // 循环依赖：本文件不得引用 resume_versions
        assertThat(sql).doesNotContain("references resume_versions");
    }

    @Test
    @DisplayName("V5：版本表含复合外键 (user_id,resume_id)→resumes(user_id,id) 与 U-3 所需被引用索引")
    void v5_versionOwnershipIndexes() {
        String sql = normalize(read("/db/migration/V5__create_resume_versions.sql"));

        assertThat(sql).contains(
                "foreign key (user_id, resume_id) references resumes (user_id, id)");
        assertThat(sql).contains("unique key uk_versions_user_resume_id (user_id, resume_id, id)");
        assertThat(sql).contains("unique key uk_versions_resume_no (resume_id, version_no)");
        assertThat(sql).contains("source enum('parse', 'user_edit', 'ai_tailored')");
        // 版本不可变：不允许 updated_at
        assertThat(sql).doesNotContain("updated_at");
    }

    @Test
    @DisplayName("V6：current_version_id 复合外键保证版本归属（同用户 + 同简历），无级联删除（U-3）")
    void v6_compositeFkGuaranteesOwnership() {
        String sql = normalize(read("/db/migration/V6__alter_resumes_add_current_version_fk.sql"));

        assertThat(sql).contains("alter table resumes");
        assertThat(sql).contains(
                "foreign key (user_id, id, current_version_id) references resume_versions (user_id, resume_id, id)");
        assertThat(sql).contains("on delete restrict");
        assertThat(sql).contains("on update restrict");
        assertThat(sql).doesNotContain("cascade");
        assertThat(sql).doesNotContain("foreign_key_checks");
    }

    @Test
    @DisplayName("迁移编号连续：V1~V6 存在且无缺失（按文件名核对）")
    void migrationNumbering_isContinuous() throws Exception {
        // 通过 classpath 检查已知六个文件均存在（无法列目录时不强求顺序，只保证齐全）
        for (String name : new String[] {
                "/db/migration/V1__create_users.sql",
                "/db/migration/V2__create_user_sessions.sql",
                "/db/migration/V3__create_user_profiles.sql",
                "/db/migration/V4__create_resumes.sql",
                "/db/migration/V5__create_resume_versions.sql",
                "/db/migration/V6__alter_resumes_add_current_version_fk.sql"}) {
            try (InputStream in = getClass().getResourceAsStream(name)) {
                assertThat(in).as(name).isNotNull();
            }
        }
    }
}
