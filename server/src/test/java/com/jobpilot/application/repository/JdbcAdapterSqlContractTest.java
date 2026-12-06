package com.jobpilot.application.repository;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import com.jobpilot.approval.repository.ApprovalAuditRepository;
import com.jobpilot.approval.repository.JdbcApprovalAuditRepository;
import com.jobpilot.approval.repository.JdbcApprovalRepository;

/**
 * JDBC 适配器的<b>静态 SQL 形状</b>测试（E.7-D）。
 *
 * <p><b>这不是数据库测试，也不代表 SQL 已能执行</b>：只断言三条可静态检查的契约：
 * <ol>
 *   <li>每条读写 SQL 都带 {@code user_id} 条件（租户隔离不可被遗忘）；</li>
 *   <li>所有变量都是占位符 {@code ?}（无字符串拼接注入面）；</li>
 *   <li>CAS 语句包含必要的状态/时间条件（消费一次、过期拒绝）。</li>
 * </ol>
 * 真实执行、ENUM/JSON 往返、外键与并发行为需 MySQL 环境 → <b>BLOCKED</b>。
 */
class JdbcAdapterSqlContractTest {

    private static int placeholders(String sql) {
        int count = 0;
        for (int i = 0; i < sql.length(); i++) {
            if (sql.charAt(i) == '?') {
                count++;
            }
        }
        return count;
    }

    @Test
    @DisplayName("application_versions：所有读写语句都带 user_id，插入 9 个占位符")
    void versionSqlIsTenantScopedAndParameterized() {
        assertThat(JdbcApplicationVersionRepository.INSERT_SQL)
                .contains("user_id")
                .contains("application_version")
                .doesNotContain("'");
        assertThat(placeholders(JdbcApplicationVersionRepository.INSERT_SQL)).isEqualTo(9);

        assertThat(JdbcApplicationVersionRepository.FIND_VERSION_SQL)
                .contains("user_id = ?")
                .contains("application_id = ?");
        assertThat(JdbcApplicationVersionRepository.FIND_VERSIONS_SQL)
                .contains("user_id = ?")
                .contains("application_id = ?");
        assertThat(JdbcApplicationVersionRepository.FIND_CURRENT_SQL)
                .contains("user_id = ?")
                .contains("ORDER BY version_no DESC");
        assertThat(JdbcApplicationVersionRepository.DELETE_VERSION_SQL)
                .contains("user_id = ?")
                .contains("application_id = ?");
        // E.10-C / N-7、N-9：版本号分配与上限判定改为"当前读整组 version_no"，
        // 不再用 SELECT MAX(...)+1（聚合查询无法加锁定子句，且会读 RR 快照）。
        assertThat(JdbcApplicationVersionRepository.VERSION_NOS_FOR_UPDATE_SQL)
                .contains("user_id = ?")
                .contains("application_id = ?")
                .contains("kind = ?")
                .contains("FOR UPDATE");
        assertThat(JdbcApplicationVersionRepository.FIND_CURRENT_FOR_UPDATE_SQL)
                .contains("ORDER BY version_no DESC")
                .contains("FOR UPDATE");
    }

    @Test
    @DisplayName("generation_claim_refs：重放检查与读取都带 user_id，插入 7 个占位符")
    void refsSqlIsTenantScopedAndParameterized() {
        assertThat(placeholders(JdbcGenerationClaimRefRepository.INSERT_SQL)).isEqualTo(7);
        assertThat(JdbcGenerationClaimRefRepository.COUNT_SQL).contains("user_id = ?");
        assertThat(JdbcGenerationClaimRefRepository.FIND_REFS_SQL)
                .contains("user_id = ?")
                .contains("application_version_id = ?");
    }

    @Test
    @DisplayName("E.7-D1 引用插入：列清单不含 id（主键由库生成），无 MAX(id) 分配")
    void refInsertDoesNotAllocatePrimaryKey() {
        assertThat(JdbcGenerationClaimRefRepository.INSERT_SQL)
                .contains("INSERT INTO generation_claim_refs (user_id")
                .doesNotContain("(id,")
                .doesNotContain("MAX(id)");
        assertThat(placeholders(JdbcGenerationClaimRefRepository.INSERT_SQL)).isEqualTo(7);
    }

    @Test
    @DisplayName("E.7-D1 审批临界区：行锁 SQL 使用 FOR UPDATE 且带 user_id")
    void approvalLockUsesForUpdate() {
        assertThat(JdbcApprovalRepository.LOCK_APPLICATION_SQL)
                .containsIgnoringCase("FOR UPDATE")
                .contains("user_id = ?")
                .contains("applications")
                .doesNotContain("MAX(");
    }

    @Test
    @DisplayName("approvals：CAS 消费含 status/consumed_at/expires_at 三重条件，全部带 user_id")
    void approvalSqlGuardsSingleConsume() {
        assertThat(JdbcApprovalRepository.CAS_CONSUME_SQL)
                .contains("user_id = ?")
                .contains("status = ?")
                .contains("consumed_at IS NULL")
                .contains("expires_at IS NULL OR expires_at > ?");
        // SET status / SET consumed_at / id / user_id / expected status / now = 6 个占位符
        assertThat(placeholders(JdbcApprovalRepository.CAS_CONSUME_SQL)).isEqualTo(6);

        assertThat(JdbcApprovalRepository.CAS_VOID_SQL)
                .contains("user_id = ?")
                .contains("status = ?");
        assertThat(JdbcApprovalRepository.FIND_BY_ID_SQL).contains("user_id = ?");
        assertThat(JdbcApprovalRepository.FIND_BY_USER_SQL).contains("user_id = ?");
        assertThat(JdbcApprovalRepository.FIND_APPROVED_BY_APP_KIND_SQL)
                .contains("user_id = ?")
                .contains("application_id = ?");
        assertThat(placeholders(JdbcApprovalRepository.INSERT_SQL)).isEqualTo(12);
    }

    @Test
    @DisplayName("action_logs：审批审计只 INSERT/SELECT，无 UPDATE/DELETE")
    void auditSqlIsAppendOnly() {
        assertThat(placeholders(JdbcApprovalAuditRepository.INSERT_SQL)).isEqualTo(6);
        assertThat(JdbcApprovalAuditRepository.INSERT_SQL.toUpperCase())
                .contains("INSERT INTO ACTION_LOGS")
                .doesNotContain("UPDATE", "DELETE");
        assertThat(JdbcApprovalAuditRepository.FIND_BY_APPROVAL_SQL)
                .contains("user_id = ?")
                .contains("entity_type = ?")
                .contains("entity_id = ?");
        assertThat(ApprovalAuditRepository.ENTITY_APPROVAL).isEqualTo("approval");
    }
}
