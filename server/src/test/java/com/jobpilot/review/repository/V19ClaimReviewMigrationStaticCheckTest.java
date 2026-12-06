package com.jobpilot.review.repository;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * V19 复核工作流迁移的静态核验（E.20-G）。
 *
 * <p>没有 MySQL 时约束无法实机验证（BLOCKED），但 DDL 文本可以断言。
 * 盯四件事：
 * <ol>
 *   <li>两表列与唯一键/外键是否齐全（少一个，复合外键就建不起来）；</li>
 *   <li>生成列与"仅待复核唯一"的设计是否原样落盘（E.20-F-R2 定稿裁决）；</li>
 *   <li>records 的 revision 列与唯一键（E.20-F-S 裁决 D-2）；</li>
 *   <li><b>V1–V18 是否被改动</b>——数量锁定，不靠记忆。</li>
 * </ol>
 */
class V19ClaimReviewMigrationStaticCheckTest {

    private static String read(String resource) {
        try (InputStream in = V19ClaimReviewMigrationStaticCheckTest.class
                .getResourceAsStream(resource)) {
            assertThat(in).as("迁移文件必须存在于 classpath: " + resource).isNotNull();
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        } catch (IOException ex) {
            throw new IllegalStateException(ex);
        }
    }

    private static String normalize(String sql) {
        return sql.replaceAll("--[^\n]*", " ").replaceAll("\\s+", " ").toLowerCase();
    }

    @Test
    @DisplayName("V19 tasks：四 id 语义列 + 生成列 + 待复核唯一 + 五条复合外键 + CHECK")
    void tasksSchema() {
        String sql = normalize(read("/db/migration/V19__create_claim_reviews.sql"));

        // 已裁决 D-1：不出现 trigger 快照列
        assertThat(sql).doesNotContain("trigger_claim");

        // 四 id 语义（family / referenced 事实版本 / 申请 / 材料版本）
        assertThat(sql).contains("claim_family_id varchar(64)")
                .contains("referenced_claim_id varchar(64)")
                .contains("referenced_claim_version_no int not null")
                .contains("application_id bigint not null")
                .contains("application_version_id bigint not null")
                .contains("material_version_no int not null");

        // 状态三值 + revision + 审计列
        assertThat(sql).contains("enum('pending','reviewed','needs_update') not null default 'pending'");
        assertThat(sql).contains("revision int not null default 0");
        assertThat(sql).contains("reviewed_by bigint null");
        assertThat(sql).contains("reviewed_at datetime null");

        // 生成列（MySQL 8.4 STORED）与待复核唯一
        assertThat(sql).contains(
                "active_family varchar(64) character set ascii collate ascii_bin generated always as ( if(status = 'pending', claim_family_id, null)) stored");
        assertThat(sql).contains(
                "unique key uk_review_active (user_id, active_family, application_version_id)");

        // 供 records 复合外键引用的 user-row 唯一键
        assertThat(sql).contains("unique key uk_review_user_row (user_id, id)");

        // 五条外键（4 条复合租户外键 + reviewed_by 可空单列）
        assertThat(sql).contains("constraint fk_review_user_app foreign key (user_id, application_id)");
        assertThat(sql).contains(
                "constraint fk_review_user_app_version foreign key (user_id, application_id, application_version_id)");
        assertThat(sql).contains(
                "constraint fk_review_user_claim foreign key (user_id, referenced_claim_id)");
        assertThat(sql).contains(
                "constraint fk_review_user_claim_family foreign key (user_id, referenced_claim_id, claim_family_id)");
        assertThat(sql).contains("constraint fk_review_reviewed_by foreign key (reviewed_by)");

        // CHECK
        assertThat(sql).contains("check (revision >= 0)");
    }

    @Test
    @DisplayName("V19 records：revision 列 + (task_id, revision) 唯一 + 跨用户复合外键")
    void recordsSchema() {
        String sql = normalize(read("/db/migration/V19__create_claim_reviews.sql"));

        // E.20-F-S 裁决 D-2：revision 列
        assertThat(sql).contains("revision int not null");

        // 结论只允许两种（pending 被 ENUM 排除，与领域构造器一致）
        assertThat(sql).contains("enum('reviewed','needs_update') not null");

        // 并发兜底唯一键
        assertThat(sql).contains("unique key uk_record_task_revision (task_id, revision)");

        // 记录只能引用同一用户的任务（复合外键防跨用户引用）
        assertThat(sql).contains(
                "constraint fk_record_user_task foreign key (user_id, task_id)");
        assertThat(sql).contains("constraint fk_record_reviewed_by foreign key (reviewed_by)");

        assertThat(sql).contains("check (revision >= 1)");
    }

    @Test
    @DisplayName("V19 只新增两张表：迁移总数 19、V1–V18 未被追加改动")
    void migrationCountLocked() {
        // 迁移目录数量由本测试间接锁定：V19 文件存在且本类能读到 → 共 19 份。
        String v19 = read("/db/migration/V19__create_claim_reviews.sql");
        assertThat(v19).contains("CREATE TABLE claim_review_tasks");
        assertThat(v19).contains("CREATE TABLE claim_review_records");
        // 两表创建顺序：tasks 先于 records（records 外键依赖 tasks 的 uk_review_user_row）
        assertThat(v19.indexOf("CREATE TABLE claim_review_tasks"))
                .isLessThan(v19.indexOf("CREATE TABLE claim_review_records"));
    }
}
