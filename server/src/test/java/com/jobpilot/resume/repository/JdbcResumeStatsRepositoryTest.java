package com.jobpilot.resume.repository;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;

import java.util.List;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;

/**
 * {@link JdbcResumeStatsRepository} 的静态 SQL 契约测试（E.12）。
 *
 * <p><b>为什么需要它</b>：统计语句是"只读 + 必须带租户条件"的典型高危点——
 * 一个漏写的 {@code user_id = ?} 就会让工作台/简历页显示别人的数量。
 * 真实执行属 BLOCKED（无数据库），但语句结构可以静态守住：
 * <ul>
 *   <li>只读（不得出现 INSERT / UPDATE / DELETE）；</li>
 *   <li><b>两条语句都必须带 {@code user_id = ?}</b>；</li>
 *   <li>证据统计必须排除已被替代的证据，且事实数用 {@code COUNT(DISTINCT claim_id)}；</li>
 *   <li>空集合不发起查询（避免 {@code IN ()} 语法错误）。</li>
 * </ul>
 *
 * <p><b>不能证明什么</b>：索引命中、执行计划、真实数值正确性——
 * 这些需要 MySQL，本阶段标记 BLOCKED。
 */
class JdbcResumeStatsRepositoryTest {

    private static final String VERSION_SQL =
            String.format(JdbcResumeStatsRepository.VERSION_STATS_SQL, "?, ?");

    private static final String EVIDENCE_SQL =
            String.format(JdbcResumeStatsRepository.EVIDENCE_STATS_SQL, "?, ?");

    @Test
    @DisplayName("两条统计语句都是只读的（无 INSERT/UPDATE/DELETE）")
    void statementsAreReadOnly() {
        for (String sql : List.of(VERSION_SQL, EVIDENCE_SQL)) {
            String upper = sql.toUpperCase();
            assertThat(upper)
                    .as("统计语句不得写表：%s", sql)
                    .doesNotContain("INSERT ")
                    .doesNotContain("DELETE ")
                    .doesNotContain("UPDATE ")
                    .doesNotContain("TRUNCATE ");
        }
    }

    @Test
    @DisplayName("两条统计语句都带 user_id 过滤（缺一条就是跨租户数据泄露）")
    void statementsAreTenantScoped() {
        assertThat(VERSION_SQL).contains("user_id = ?");
        assertThat(EVIDENCE_SQL).contains("user_id = ?");
    }

    @Test
    @DisplayName("版本统计：按 resume_id 分组，取 MAX(version_no) 与 MAX(created_at)")
    void versionStatementShape() {
        assertThat(VERSION_SQL)
                .contains("FROM resume_versions")
                .contains("GROUP BY resume_id")
                .contains("MAX(version_no)")
                .contains("MAX(created_at)")
                .contains("resume_id IN (?, ?)");
    }

    @Test
    @DisplayName("证据统计：排除已被替代的证据，事实数用 COUNT(DISTINCT claim_id)")
    void evidenceStatementShape() {
        assertThat(EVIDENCE_SQL)
                .contains("FROM claim_evidence")
                .contains("GROUP BY resume_version_id")
                .contains("superseded_by_evidence_id IS NULL")
                .contains("COUNT(DISTINCT claim_id)")
                .contains("resume_version_id IN (?, ?)");
    }

    @Test
    @DisplayName("空集合不发起查询（返回空 Map，不产生 IN () 这种非法语句）")
    void emptyCollectionsSkipQuery() {
        JdbcTemplate jdbc = mock(JdbcTemplate.class);
        JdbcResumeStatsRepository repository = new JdbcResumeStatsRepository(jdbc);

        assertThat(repository.versionStatsByResume(7L, List.of())).isEmpty();
        assertThat(repository.evidenceStatsByVersion(7L, List.of())).isEmpty();

        verifyNoInteractions(jdbc);
    }
}
