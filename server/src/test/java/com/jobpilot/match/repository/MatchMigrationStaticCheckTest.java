package com.jobpilot.match.repository;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * V9 迁移静态核验（E.4-A）。
 *
 * <p>没有 MySQL 时数据库约束无法实机验证（BLOCKED），但 DDL 文本可以静态断言：
 * 五列唯一键、判定取值 CHECK、分数范围 CHECK、单列外键、**没有级联删除**。
 * 这是一层"不会因为疏忽而丢约束"的守卫。
 */
class MatchMigrationStaticCheckTest {

    private static String read() {
        String resource = "/db/migration/V9__create_job_matches.sql";
        try (InputStream in = MatchMigrationStaticCheckTest.class.getResourceAsStream(resource)) {
            assertThat(in).as("迁移文件必须存在于 classpath: " + resource).isNotNull();
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        } catch (IOException ex) {
            throw new IllegalStateException(ex);
        }
    }

    private static String normalize(String sql) {
        return sql.replaceAll("--[^\n]*", " ")
                .replaceAll("\\s+", " ")
                .toLowerCase();
    }

    @Test
    @DisplayName("五列唯一键包含算法版本与权重版本（换权重不覆盖历史）")
    void uniqueKeyIncludesVersions() {
        String sql = normalize(read());
        assertThat(sql).contains(
                "unique key uk_matches_user_job_version_model_weight "
                        + "(user_id, job_id, resume_version_id, model_version, weight_config_version)");
    }

    @Test
    @DisplayName("verdict 取值受 CHECK 限制（Q-16 候选取值，不是任意字符串）")
    void verdictIsConstrained() {
        String sql = normalize(read());
        assertThat(sql).contains("verdict varchar(32) not null");
        assertThat(sql).contains("ck_matches_verdict check (verdict in (");
        assertThat(sql).contains("'matched'", "'partially_matched'", "'not_matched'",
                "'insufficient_evidence'", "'conflicting_evidence'");
    }

    @Test
    @DisplayName("score_total 为 DECIMAL(6,3) 且 CHECK 在 [0,100]（Q-15 候选取值）")
    void scoreIsBounded() {
        String sql = normalize(read());
        assertThat(sql).contains("score_total decimal(6,3) not null");
        assertThat(sql).contains("check (score_total >= 0 and score_total <= 100)");
    }

    @Test
    @DisplayName("外键均为单列（ddl-spec §3.11 明确），且无级联删除")
    void foreignKeysAreSingleColumnWithoutCascade() {
        String sql = normalize(read());
        assertThat(sql).contains("foreign key (user_id) references users (id)");
        assertThat(sql).contains("foreign key (job_id) references jobs (id)");
        assertThat(sql).contains("foreign key (resume_version_id) references resume_versions (id)");
        assertThat(sql).doesNotContain("on delete cascade");
        assertThat(sql).doesNotContain("on delete set null");
        assertThat(sql).doesNotContain("foreign_key_checks");
    }

    @Test
    @DisplayName("JSON 列与时间列与 ddl-spec §3.11 一致；没有 updated_at（结果不可变）")
    void columnsMatchSpec() {
        String sql = normalize(read());
        assertThat(sql).contains("dim_scores json null");
        assertThat(sql).contains("reasons json null");
        assertThat(sql).contains("gaps json null");
        assertThat(sql).contains("hard_gates json null");
        assertThat(sql).contains("created_at datetime not null default current_timestamp");
        assertThat(sql).doesNotContain("updated_at");
    }

    @Test
    @DisplayName("文件显式声明只生成未执行（防止被误当作已应用）")
    void fileDeclaresNotExecuted() {
        String raw = read();
        assertThat(raw).contains("未执行");
        assertThat(raw).contains("Q-15", "Q-16");
    }
}
