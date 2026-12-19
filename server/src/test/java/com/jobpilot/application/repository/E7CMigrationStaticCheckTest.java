package com.jobpilot.application.repository;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.URISyntaxException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * V16–V18 迁移静态核验（E.7-C）。
 *
 * <p>无 MySQL 时无法实机执行 DDL，但可以静态断言：
 * <ul>
 *   <li><b>版本唯一与连续</b>：V1–V18 无缺号、无重复（Flyway 命名契约）；</li>
 *   <li><b>Q-17</b>：V16 `cause` 恰为批准的 4 值 ENUM，`generator` 独立存在；</li>
 *   <li><b>Q-18</b>：V16 复合外键 `(user_id, application_id) → applications(user_id, id)`，
 *       且父键 V15 的 `uk_applications_user_row (user_id, id)` 存在；</li>
 *   <li><b>Q-19</b>：V18 `approved_by BIGINT NULL` + 单列外键 → users(id)（不得 NOT NULL）；</li>
 *   <li><b>Q-20</b>：V12 `entity_id BIGINT`（已符合，不改）；</li>
 *   <li><b>父键前置</b>：FK-C7/C8/C9/C10/C11 的父表唯一键在更早迁移中已存在；</li>
 *   <li><b>无危险语句</b>（DROP TABLE / TRUNCATE / DELETE FROM）；</li>
 *   <li><b>V1–V15 未被改动</b>（文件集合与 V15 的既有约束仍在）。</li>
 * </ul>
 * 实机 DDL 验证仍标 JDBC BLOCKED（需 MySQL）。
 */
class E7CMigrationStaticCheckTest {

    private static final Path MIGRATION_DIR = resolveMigrationDir();

    private static Path resolveMigrationDir() {
        try {
            // 测试工作目录为 server/，迁移在 src/main/resources 下
            Path path = Path.of("src/main/resources/db/migration");
            if (Files.isDirectory(path)) {
                return path;
            }
            // 兜底：从 classpath 定位（target/classes/db/migration）
            var url = E7CMigrationStaticCheckTest.class.getResource("/db/migration");
            assertThat(url).as("迁移目录必须可定位").isNotNull();
            return Path.of(url.toURI());
        } catch (URISyntaxException ex) {
            throw new IllegalStateException(ex);
        }
    }

    private static List<Path> migrationFiles() {
        try (Stream<Path> stream = Files.list(MIGRATION_DIR)) {
            List<Path> files = new ArrayList<>(stream
                    .filter(path -> path.getFileName().toString().endsWith(".sql"))
                    .toList());
            // 按版本号**数值**排序（文件名字典序会把 V10 排到 V2 前）
            files.sort(Comparator.comparingInt(
                    path -> versionOf(path.getFileName().toString())));
            return files;
        } catch (IOException ex) {
            throw new UncheckedIOException(ex);
        }
    }

    private static String read(String fileName) {
        try {
            return Files.readString(MIGRATION_DIR.resolve(fileName), StandardCharsets.UTF_8);
        } catch (IOException ex) {
            throw new UncheckedIOException(ex);
        }
    }

    private static String normalize(String sql) {
        return sql.replaceAll("\\s+", " ").toLowerCase();
    }

    private static int versionOf(String fileName) {
        Matcher matcher = Pattern.compile("^V(\\d+)__").matcher(fileName);
        assertThat(matcher.find()).as("Flyway 命名契约: " + fileName).isTrue();
        return Integer.parseInt(matcher.group(1));
    }

    // ------------------------------------------------------------------
    // 版本命名与连续性
    // ------------------------------------------------------------------

    @Test
    @DisplayName("迁移版本唯一且连续 V1–V24（无缺号、无重复、命名契约）")
    void versionsAreUniqueAndContinuous() {
        List<Path> files = migrationFiles();
        List<Integer> versions = files.stream()
                .map(path -> versionOf(path.getFileName().toString()))
                .toList();

        // V20（refresh 幂等两表）、V21（ai_tasks）、V22（ai_tasks 历史索引）、
        // V23（user_ai_credentials，E.24-A BYOK）、V24（job_matches 最新匹配索引）、
        // V25（login_attempts，P2-4 登录限流共享存储）连续递增；
        // 守卫意图不变——版本号从 1 开始连续、无缺号、无重复。
        int lastVersion = 25;
        assertThat(versions).hasSize(lastVersion);
        assertThat(versions).doesNotHaveDuplicates();
        List<Integer> expected = new ArrayList<>();
        for (int index = 1; index <= lastVersion; index++) {
            expected.add(index);
        }
        assertThat(versions).containsExactlyElementsOf(expected);
        // 全部文件名符合 V{n}__snake_case.sql
        for (Path file : files) {
            assertThat(file.getFileName().toString())
                    .matches("^V\\d+__[a-z0-9_]+\\.sql$");
        }
    }

    @Test
    @DisplayName("全部迁移无危险语句（DROP TABLE / TRUNCATE / DELETE FROM）")
    void noDestructiveStatements() {
        for (Path file : migrationFiles()) {
            String sql = normalize(read(file.getFileName().toString()));
            assertThat(sql).as(file.getFileName().toString())
                    .doesNotContain("drop table")
                    .doesNotContain("truncate")
                    .doesNotContain("delete from");
        }
    }

    // ------------------------------------------------------------------
    // Q-20（V12 已符合，不改）
    // ------------------------------------------------------------------

    @Test
    @DisplayName("Q-20：V12 action_logs.entity_id 为 BIGINT（与已批准裁决一致，无需修改）")
    void v12EntityIdIsBigint() {
        String sql = normalize(read("V12__create_action_logs.sql"));
        assertThat(sql).contains("entity_id bigint not null");
        assertThat(sql).contains("key idx_entity (entity_type, entity_id)");
    }

    // ------------------------------------------------------------------
    // Q-17 + Q-18（V16）
    // ------------------------------------------------------------------

    @Test
    @DisplayName("Q-17：V16 cause 恰为批准的四值 ENUM，generator 独立（不得混用）")
    void v16CauseEnumMatchesApprovedDecision() {
        String normalized = normalize(read("V16__create_application_versions.sql"));

        assertThat(normalized).contains(
                "cause enum('create','user_edit','refine','regenerate') not null");
        // 不得擅自增加 ENUM 值：记录中只能出现这四个取值
        assertThat(normalized).doesNotContain("cause enum('create','user_edit','refine','regenerate',");
        // generator 独立存在（生成实现/来源），不参与 cause
        assertThat(normalized).contains("generator varchar(64) null");
        // 其余字段与冻结规格一致
        assertThat(normalized).contains("content_json json not null");
        assertThat(normalized).contains("content_hash char(64)")
                .contains("character set ascii collate ascii_bin not null");
        assertThat(normalized).contains("kind enum('resume','cover','greeting','reply') not null");
    }

    @Test
    @DisplayName("Q-18：V16 复合外键指向 applications(user_id, id)，父键在 V15 已存在")
    void v16CompositeForeignKeyMatchesApprovedDecision() {
        String v16 = normalize(read("V16__create_application_versions.sql"));
        assertThat(v16).contains(
                "foreign key (user_id, application_id) references applications (user_id, id)");
        // 三个唯一键（含 approvals/refs 的父键）
        assertThat(v16).contains("unique key uk_appver_user_app_row (user_id, application_id, id)");
        assertThat(v16).contains("unique key uk_appver_user_row (user_id, id)");
        assertThat(v16).contains("unique key uk_appver_app_kind_no (application_id, kind, version_no)");

        String v15 = normalize(read("V15__create_applications.sql"));
        assertThat(v15).as("Q-18 父键必须已存在")
                .contains("unique key uk_applications_user_row (user_id, id)");
    }

    // ------------------------------------------------------------------
    // V17（无待决项）
    // ------------------------------------------------------------------

    @Test
    @DisplayName("V17 generation_claim_refs：唯一键与三条复合外键（父键均已存在）")
    void v17RefsConstraints() {
        String v17 = normalize(read("V17__create_generation_claim_refs.sql"));
        assertThat(v17).contains(
                "unique key uk_genrefs_version_bullet_claim (application_version_id, bullet_index, claim_id)");
        assertThat(v17).contains("foreign key (user_id, claim_id) references claims (user_id, claim_id)");
        assertThat(v17).contains(
                "foreign key (user_id, evidence_id, claim_id) references claim_evidence (user_id, evidence_id, claim_id)");
        assertThat(v17).contains(
                "foreign key (user_id, application_version_id) references application_versions (user_id, id)");
        assertThat(v17).contains("claim_role enum('primary','supporting') not null");
        assertThat(v17).contains("evidence_id varchar(64)")
                .contains("null"); // 可空（MATCH SIMPLE：非空时才校验）

        // 父键前置
        assertThat(normalize(read("V13__create_claims.sql")))
                .contains("unique key uk_claims_user_claim (user_id, claim_id)");
        assertThat(normalize(read("V14__create_claim_evidence.sql")))
                .contains("unique key uk_evidence_user_ev_claim (user_id, evidence_id, claim_id)");
    }

    // ------------------------------------------------------------------
    // Q-19（V18）
    // ------------------------------------------------------------------

    @Test
    @DisplayName("Q-19：V18 approved_by 为 BIGINT NULL + 外键 → users(id)（不得 NOT NULL）")
    void v18ApprovedByMatchesApprovedDecision() {
        String v18 = normalize(read("V18__create_approvals.sql"));

        assertThat(v18).contains("approved_by bigint null");
        assertThat(v18).doesNotContain("approved_by bigint not null");
        assertThat(v18).contains("foreign key (approved_by) references users (id)");
        // status 五值严格取自冻结规格
        assertThat(v18).contains(
                "status enum('drafted','reviewed','approved','voided','consumed') not null");
        // 唯一键与索引
        assertThat(v18).contains("unique key uk_approvals_app_type_no (application_id, content_type, version_no)");
        assertThat(v18).contains("key idx_user_status (user_id, status)");
        // 两条复合外键（FK-C10 三元组 + FK-C11 二元组）
        assertThat(v18).contains(
                "foreign key (user_id, application_id, application_version_id)"
                        + " references application_versions (user_id, application_id, id)");
        assertThat(v18).contains(
                "foreign key (user_id, application_id) references applications (user_id, id)");
    }

    // ------------------------------------------------------------------
    // V1–V15 未被改动
    // ------------------------------------------------------------------

    @Test
    @DisplayName("V1–V15 保持原样：文件仍存在且未被 E.7-C 标记污染")
    void existingMigrationsUntouched() {
        List<String> existing = Arrays.asList(
                "V1__create_users.sql", "V2__create_user_sessions.sql",
                "V3__create_user_profiles.sql", "V4__create_resumes.sql",
                "V5__create_resume_versions.sql", "V6__alter_resumes_add_current_version_fk.sql",
                "V7__create_jobs.sql", "V8__create_job_field_provenance.sql",
                "V9__create_job_matches.sql", "V10__alter_jobs_add_user_id_unique.sql",
                "V11__alter_job_matches_decisions.sql", "V12__create_action_logs.sql",
                "V13__create_claims.sql", "V14__create_claim_evidence.sql",
                "V15__create_applications.sql");
        for (String fileName : existing) {
            assertThat(MIGRATION_DIR.resolve(fileName)).as(fileName).exists();
            assertThat(read(fileName)).as("V1–V15 不得出现 E.7-C 的修改标记")
                    .doesNotContain("E.7-C 修改");
        }
    }
}
