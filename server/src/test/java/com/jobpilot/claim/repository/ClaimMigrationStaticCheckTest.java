package com.jobpilot.claim.repository;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * 事实层迁移的静态核验（E.4-D，V12/V13/V14）。
 *
 * <p>没有 MySQL 时约束无法实机验证（BLOCKED），但 DDL 文本可以断言。
 * 这里盯三件事：
 * <ol>
 *   <li>列与唯一键/外键是否齐全（少一个，复合外键就建不起来）；</li>
 *   <li>CHECK 是否与"类型 → 字段"规则一致（resume_excerpt 无确认记录、user_statement 必有）；</li>
 *   <li><b>历史迁移是否被改动</b>——V7/V9/V10/V11 的形态用机器锁定，而不是靠记忆。</li>
 * </ol>
 */
class ClaimMigrationStaticCheckTest {

    private static String read(String resource) {
        try (InputStream in = ClaimMigrationStaticCheckTest.class.getResourceAsStream(resource)) {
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
    @DisplayName("V13 claims：三列身份 + 6 个唯一键 + supersedes 复合外键")
    void claimsSchema() {
        String sql = normalize(read("/db/migration/V13__create_claims.sql"));

        assertThat(sql).contains("claim_family_id").contains("claim_id").contains("version_no int not null");
        assertThat(sql).contains("enum('skill', 'experience', 'education', 'project', 'achievement', 'certification')");
        assertThat(sql).contains("enum('resume_parsed', 'user_provided', 'ai_extracted')");
        assertThat(sql).contains("enum('verified', 'needs_review', 'rejected')");

        assertThat(sql).contains("unique key uk_claims_user_claim (user_id, claim_id)");
        assertThat(sql).contains("unique key uk_claims_user_row (user_id, id)");
        assertThat(sql).contains("unique key uk_claims_user_family_ver (user_id, claim_family_id, version_no)");
        assertThat(sql).contains("unique key uk_claims_user_claim_family (user_id, claim_id, claim_family_id)");
        assertThat(sql).contains("unique key uk_claims_user_family_row (user_id, claim_family_id, id)");
        assertThat(sql).contains("unique key uk_claims_user_type_hash (user_id, claim_type, claim_text_hash)");

        // supersedes 只能指向同用户、同 family
        assertThat(sql).contains("foreign key (user_id, claim_family_id, supersedes_id)");
        assertThat(sql).contains("references claims (user_id, claim_family_id, id)");

        // Q-11 未裁决：不得出现 confidence 的 CHECK（不替用户决定）
        assertThat(sql).doesNotContain("check (confidence");
    }

    @Test
    @DisplayName("V14 claim_evidence：4 唯一键 + 4 外键 + 6 CHECK（含禁止自指）")
    void evidenceSchema() {
        String sql = normalize(read("/db/migration/V14__create_claim_evidence.sql"));

        assertThat(sql).contains("unique key uk_evidence_user (user_id, evidence_id)");
        assertThat(sql).contains("unique key uk_evidence_user_ev_claim (user_id, evidence_id, claim_id)");
        assertThat(sql).contains("unique key uk_evidence_user_family_ev (user_id, claim_family_id, evidence_id)");
        assertThat(sql).contains(
                "unique key uk_evidence_user_claim_family_ev (user_id, claim_id, claim_family_id, evidence_id)");

        // FK1：证据属于该 Claim 版本，且 family 一致
        assertThat(sql).contains("foreign key (user_id, claim_id, claim_family_id)");
        assertThat(sql).contains("references claims (user_id, claim_id, claim_family_id)");
        // FK2：证据锚定的版本属于同一用户
        assertThat(sql).contains("foreign key (user_id, resume_version_id)");
        // FK3：确认记录属于同一用户（依赖 V12 先建 action_logs）
        assertThat(sql).contains("foreign key (user_id, confirmation_log_id)");
        assertThat(sql).contains("references action_logs (user_id, id)");
        // FK4：替代目标同 family、允许跨版本
        assertThat(sql).contains("foreign key (user_id, claim_family_id, superseded_by_evidence_id)");

        // CHECK 与类型规则
        assertThat(sql).contains("chk_evidence_excerpt_no_confirmation");
        assertThat(sql).contains("chk_evidence_statement_needs_confirmation");
        assertThat(sql).contains("chk_evidence_excerpt_needs_version");
        assertThat(sql).contains("chk_evidence_statement_shape");
        assertThat(sql).contains("chk_evidence_doc_needs_key");
        assertThat(sql).contains("chk_evidence_no_self_supersede");

        // 不得级联删除证据（审计资产）
        assertThat(sql).doesNotContain("on delete cascade");
    }

    @Test
    @DisplayName("V12 action_logs：复合外键前提 (user_id, id) 唯一键 + entity_id 为 Q-20 候选 BIGINT")
    void actionLogsSchema() {
        String sql = normalize(read("/db/migration/V12__create_action_logs.sql"));

        assertThat(sql).contains("unique key uk_action_logs_user_id (user_id, id)");
        assertThat(sql).contains("entity_type").contains("entity_id bigint not null");
        assertThat(sql).contains("created_at datetime not null default current_timestamp");
        // Q-20 待决必须在文件里留痕（不是默默定稿）
        assertThat(normalize(read("/db/migration/V12__create_action_logs.sql")))
                .contains("q-20");
    }

    @Test
    @DisplayName("历史迁移未被改动：V7/V9/V10/V11 保持既有形态")
    void historicalMigrationsUntouched() {
        String v7 = normalize(read("/db/migration/V7__create_jobs.sql"));
        assertThat(v7).contains("create table jobs").contains("uk_jobs_user_dedupe");

        String v9 = normalize(read("/db/migration/V9__create_job_matches.sql"));
        assertThat(v9).contains("score_total decimal(6,3) not null");

        String v10 = normalize(read("/db/migration/V10__alter_jobs_add_user_id_unique.sql"));
        assertThat(v10).contains("uk_jobs_user_id");

        String v11 = normalize(read("/db/migration/V11__alter_job_matches_decisions.sql"));
        assertThat(v11).contains("score_total").contains("resume_id");
        // E.4-C1 未引入新迁移；E.4-D 的迁移编号从 V12 开始
        assertThat(v11).doesNotContain("claim");
    }
}
