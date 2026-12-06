package com.jobpilot.application.repository;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * 申请模块迁移静态核验（E.6-A）。
 *
 * <p>无 MySQL 时无法实机验证 DDL，但可以静态断言 V15 与冻结设计一致：
 * status 七值 ENUM、source/completion_source 两值 ENUM、UQ(user_id, job_id)
 * 业务不变量、UQ(user_id, id)（E.6-B 审批复合外键前提）、**content_hash 有意缺席**
 * （D.2 已删除，真相源在 application_versions——防止悄悄复活）。
 * application_versions / generation_claim_refs 因 Q-17/Q-18 未出迁移（见报告）。
 * 实机 DDL 验证标 JDBC BLOCKED。
 */
class ApplicationMigrationStaticCheckTest {

    private static String read(String resource) {
        try (InputStream in = ApplicationMigrationStaticCheckTest.class
                .getResourceAsStream(resource)) {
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
    @DisplayName("V15：applications 列、七值状态、两值来源、双重唯一键、租户外键")
    void v15_applicationsSchema() {
        String sql = normalize(read("/db/migration/V15__create_applications.sql"));

        // 冻结 ENUM：status 七值、source 两值、completion_source 两值（顺序按原文）
        assertThat(sql).contains("status enum('drafted','reviewed','approved',"
                + "'user_action_required', 'completed','failed','withdrawn') not null");
        assertThat(sql).contains("source enum('manual','user_reported') not null");
        assertThat(sql).contains("completion_source enum('user_reported','platform_verified') null");

        // 业务不变量与审批外键前提
        assertThat(sql).contains("unique key uk_applications_user_job (user_id, job_id)");
        assertThat(sql).contains("unique key uk_applications_user_row (user_id, id)");

        // 索引与外键
        assertThat(sql).contains("key idx_user_status (user_id, status)");
        assertThat(sql).contains("key idx_applied_at (applied_at)");
        assertThat(sql).contains("foreign key (user_id) references users (id)");
        assertThat(sql).contains("foreign key (job_id) references jobs (id)");
        assertThat(sql).contains("foreign key (resume_version_id) references resume_versions (id)");

        // 软删除
        assertThat(sql).contains("deleted_at datetime null");
    }

    @Test
    @DisplayName("V15：content_hash 有意缺席（D.2 已删除，真相源在 application_versions）")
    void v15_contentHashMustNotBeRevived() {
        String sql = normalize(read("/db/migration/V15__create_applications.sql"));
        assertThat(sql).doesNotContain("content_hash");
    }

    @Test
    @DisplayName("E.7-C：Q-17/Q-18 裁决后 V16 必须存在（原断言方向随裁决更新）")
    void gapMigrationsAreCreatedAfterDecision() {
        // E.6-A 时期此测试断言"裁决前不得创建 V16"；E.7-C 用户已正式批准 Q-17/Q-18，
        // 断言方向随之反转：V16 必须存在，且 V16–V18 的字段/约束由
        // E7CMigrationStaticCheckTest 逐项核验（不在此重复）。
        String v16 = "/db/migration/V16__create_application_versions.sql";
        try (InputStream in = getClass().getResourceAsStream(v16)) {
            assertThat(in).as("Q-17/Q-18 已裁决，V16 必须存在").isNotNull();
        } catch (IOException ex) {
            throw new IllegalStateException(ex);
        }
    }
}
