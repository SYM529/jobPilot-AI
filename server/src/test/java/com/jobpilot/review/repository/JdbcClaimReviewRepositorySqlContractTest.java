package com.jobpilot.review.repository;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Instant;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import com.jobpilot.review.domain.ClaimReviewRecord;
import com.jobpilot.review.domain.ClaimReviewStatus;
import com.jobpilot.review.domain.ClaimReviewTask;

/**
 * {@link ClaimReviewJdbcRepository} 的 SQL 静态契约（E.20-G）。
 *
 * <p><b>这不是数据库测试</b>（真实行为 BLOCKED，见 {@code JdbcClaimReviewRepositoryTest}）。
 * 只断言可静态检查的契约：
 * <ol>
 *   <li>每条读写 SQL 都带 {@code user_id} 条件——租户隔离不可被遗忘；</li>
 *   <li>任务条件更新必须带 {@code AND revision = ?}（乐观锁）；</li>
 *   <li>记录插入带 revision（E.20-F-S 裁决 D-2）；</li>
 *   <li>唯一键名常量与 V19 DDL 一致（冲突映射 40912 的判别依据）。</li>
 * </ol>
 */
class JdbcClaimReviewRepositorySqlContractTest {

    private static int placeholders(String sql) {
        int count = 0;
        for (int index = 0; index < sql.length(); index++) {
            if (sql.charAt(index) == '?') {
                count++;
            }
        }
        return count;
    }

    @Test
    @DisplayName("任务 SQL：全部带 user_id 条件；条件更新带 revision 乐观锁")
    void taskSqlTenantAndOptimisticLock() {
        assertThat(ClaimReviewJdbcRepository.INSERT_TASK_SQL).contains("user_id");
        assertThat(placeholders(ClaimReviewJdbcRepository.INSERT_TASK_SQL)).isEqualTo(14);

        assertThat(ClaimReviewJdbcRepository.FIND_BY_ID_SQL)
                .contains("user_id = ?").contains("id = ?");
        assertThat(ClaimReviewJdbcRepository.FIND_OPEN_SQL)
                .contains("user_id = ?").contains("status = 'pending'")
                .contains("application_version_id = ?").contains("claim_family_id = ?");

        // 分页 SQL 模板：user_id 恒在，status 条件按需拼接
        assertThat(ClaimReviewJdbcRepository.FIND_BY_USER_SQL).contains("user_id = ?");
        assertThat(ClaimReviewJdbcRepository.COUNT_BY_USER_SQL).contains("user_id = ?");

        // 乐观锁：WHERE 同时含 id/user_id/revision 三条件
        assertThat(ClaimReviewJdbcRepository.UPDATE_TASK_IF_REVISION_SQL)
                .contains("revision = ?")
                .contains("WHERE id = ? AND user_id = ? AND revision = ?");
        assertThat(placeholders(ClaimReviewJdbcRepository.UPDATE_TASK_IF_REVISION_SQL))
                .isEqualTo(9);

        // 族计数（影响面概览）带 user_id + family + status
        assertThat(ClaimReviewJdbcRepository.COUNT_BY_USER_FAMILY_SQL)
                .contains("user_id = ?").contains("claim_family_id = ?").contains("status = ?");
    }

    @Test
    @DisplayName("记录 SQL：插入带 revision；读取带 user_id + task_id 双条件")
    void recordSqlContract() {
        assertThat(ClaimReviewJdbcRepository.INSERT_RECORD_SQL)
                .contains("revision")
                .contains("task_id").contains("user_id");
        assertThat(placeholders(ClaimReviewJdbcRepository.INSERT_RECORD_SQL)).isEqualTo(7);

        assertThat(ClaimReviewJdbcRepository.FIND_RECORDS_SQL)
                .contains("task_id = ?").contains("user_id = ?")
                .contains("ORDER BY id ASC");
    }

    @Test
    @DisplayName("唯一键判别常量与 V19 DDL 一致；clear() 必须不可用")
    void uniqueKeyContract() {
        // 冲突映射 40912 的判别依据：消息含 uk_review_active（与 V19 DDL 中的键名逐字一致）
        assertThat(ClaimReviewJdbcRepository.ACTIVE_UNIQUE_KEY_NAME).isEqualTo("uk_review_active");

        // JDBC 实现不得提供清空能力（端口约定：仅内存替身）
        ClaimReviewJdbcRepository repository = new ClaimReviewJdbcRepository(
                new org.springframework.jdbc.core.JdbcTemplate(), java.time.Clock.systemUTC());
        org.assertj.core.api.Assertions.assertThatThrownBy(repository::clear)
                .isInstanceOf(UnsupportedOperationException.class);
    }

    @Test
    @DisplayName("submit：record.revision 与 expectedRevision 不匹配 → 拒绝（不触达 SQL）")
    void submitRejectsRevisionMismatch() {
        ClaimReviewJdbcRepository repository = new ClaimReviewJdbcRepository(
                new org.springframework.jdbc.core.JdbcTemplate(), java.time.Clock.systemUTC());
        Instant now = Instant.parse("2026-12-04T08:00:00Z");
        ClaimReviewTask task = new ClaimReviewTask(1, 101L, "fam", "clm", 1,
                11L, 21L, 1, ClaimReviewStatus.PENDING, null, null, null, 0, now, now);
        ClaimReviewTask updated = task.withSubmission(
                ClaimReviewStatus.REVIEWED, "x", 101L, now);

        // revision 不匹配（5 ≠ 0+1）→ 编程错误，立即拒绝（防御在 SQL 之前）
        assertThatThrownBy(() -> repository.submit(updated, 0,
                new ClaimReviewRecord(0, task.id(), 101L,
                        ClaimReviewStatus.REVIEWED, 5, "x", 101L, now)))
                .isInstanceOf(IllegalArgumentException.class);
    }
}
