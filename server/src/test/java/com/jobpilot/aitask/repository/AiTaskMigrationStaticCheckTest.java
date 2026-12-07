package com.jobpilot.aitask.repository;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * V21/V22 {@code ai_tasks} 迁移静态核验（MVP #13）。
 *
 * <p>无 MySQL 时的契约守卫：六值状态 ENUM、唯一幂等键、租约/重试索引、
 * 用户外键，以及 Q-22 不建 version 列的一致性。
 */
class AiTaskMigrationStaticCheckTest {

    private static String read(String resource) {
        try (InputStream in = AiTaskMigrationStaticCheckTest.class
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
    @DisplayName("V21：六值状态、幂等唯一键、租约/重试索引、用户外键")
    void v21_aiTasksSchema() {
        String sql = normalize(read("/db/migration/V21__create_ai_tasks.sql"));

        assertThat(sql).contains("status enum('queued','running','completed',"
                + "'completed_with_errors','failed','interrupted') not null default 'queued'");
        assertThat(sql).contains("unique key uk_ai_tasks_user_idempotency "
                + "(user_id, idempotency_key)");
        assertThat(sql).contains("key idx_ai_tasks_user_status (user_id, status)");
        assertThat(sql).contains("key idx_ai_tasks_lease (lease_until)");
        assertThat(sql).contains("key idx_ai_tasks_retry (next_retry_at)");
        assertThat(sql).contains("constraint fk_ai_tasks_user foreign key (user_id) "
                + "references users (id)");
        assertThat(sql).contains("retry_count int not null default 0");
        assertThat(sql).contains("lease_generation bigint not null default 0");
    }

    @Test
    @DisplayName("V21：Q-22 不建 version 列（租约代次已表达并发语义）")
    void v21_noOptimisticVersionColumn() {
        String sql = normalize(read("/db/migration/V21__create_ai_tasks.sql"));
        assertThat(sql).doesNotContain("version bigint");
        assertThat(sql).doesNotContain("version int");
    }

    @Test
    @DisplayName("V22：按用户 + 任务类型 + id 的历史查询索引")
    void v22_historyQueryIndex() {
        String sql = normalize(
                read("/db/migration/V22__add_ai_tasks_history_index.sql"));
        assertThat(sql).contains(
                "create index idx_ai_tasks_user_type_id "
                        + "on ai_tasks (user_id, task_type, id)");
    }
}
