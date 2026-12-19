package com.jobpilot.dashboard.repository;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * 工作台 SQL 契约测试（E.11 / E11-1）。
 *
 * <p>不需要数据库：只对语句常量做静态断言，守住三条不可妥协的性质：
 * <ol>
 *   <li><b>只读</b>——工作台绝不应写任何表（出现 UPDATE/DELETE/INSERT 即失败）；</li>
 *   <li><b>租户隔离</b>——每条语句都必须带 {@code user_id = ?}，
 *       否则一个用户会看到全站统计；</li>
 *   <li><b>不引入分数阈值</b>——"高匹配"只能基于既有 {@code verdict} 语义，
 *       不得出现 {@code score_total} 之类自造阈值。</li>
 * </ol>
 */
class DashboardSqlContractTest {

    private static final List<String> ALL_SQL = List.of(
            JdbcDashboardRepository.JOB_COUNTS_SQL,
            JdbcDashboardRepository.MATCHED_JOB_COUNT_SQL,
            JdbcDashboardRepository.HIGH_MATCH_JOB_COUNT_SQL,
            JdbcDashboardRepository.MATCH_TOTAL_SQL,
            JdbcDashboardRepository.DRAFT_APPLICATION_COUNT_SQL);

    @Test
    @DisplayName("工作台全部语句只读（无 UPDATE/DELETE/INSERT）且带 user_id 过滤")
    void everyStatementIsReadOnlyAndTenantScoped() {
        assertThat(ALL_SQL).hasSize(5);
        for (String sql : ALL_SQL) {
            String upper = sql.toUpperCase();
            // 只读判定用"语句开头 + 写操作关键字（带词边界）"，避免 deleted_at 这类列名误伤
            assertThat(upper)
                    .as("工作台语句必须是查询：%s", sql)
                    .startsWith("SELECT");
            assertThat(upper)
                    .as("工作台语句不得写表：%s", sql)
                    .doesNotContain("INSERT INTO")
                    .doesNotContain("DELETE FROM")
                    .doesNotContain("UPDATE ");
            assertThat(sql)
                    .as("缺少租户过滤会泄露他人统计：%s", sql)
                    .contains("user_id = ?");
        }
    }

    @Test
    @DisplayName("高匹配口径：取每个职位最新一次 verdict=matched，不使用分数阈值")
    void highMatchUsesLatestVerdictOnly() {
        assertThat(JdbcDashboardRepository.HIGH_MATCH_JOB_COUNT_SQL)
                .contains("verdict = 'matched'")
                .contains("ROW_NUMBER()")
                .contains("PARTITION BY job_id")
                .contains("ORDER BY id DESC")
                .doesNotContain("score_total");
    }

    @Test
    @DisplayName("职位计数排除软删除；匹配计数按 job_id 去重")
    void jobCountsExcludeDeletedAndMatchCountIsDistinct() {
        assertThat(JdbcDashboardRepository.JOB_COUNTS_SQL)
                .contains("deleted_at IS NULL");
        assertThat(JdbcDashboardRepository.MATCHED_JOB_COUNT_SQL)
                .contains("COUNT(DISTINCT job_id)");
        assertThat(JdbcDashboardRepository.DRAFT_APPLICATION_COUNT_SQL)
                .contains("status = 'drafted'")
                .contains("deleted_at IS NULL");
    }
}
