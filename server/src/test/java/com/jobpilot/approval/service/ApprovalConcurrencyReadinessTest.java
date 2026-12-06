package com.jobpilot.approval.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.lang.reflect.Constructor;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Transactional;

import com.jobpilot.approval.domain.Approval;
import com.jobpilot.approval.repository.InMemoryApprovalRepository;
import com.jobpilot.approval.repository.JdbcApprovalAuditRepository;
import com.jobpilot.approval.repository.JdbcApprovalRepository;
import com.jobpilot.application.domain.ApplicationEnums;
import com.jobpilot.application.domain.ApplicationStatus;
import com.jobpilot.application.domain.ApplicationVersion;
import com.jobpilot.application.domain.ApplicationVersionCause;
import com.jobpilot.application.domain.ApplicationVersionKind;
import com.jobpilot.application.repository.ApplicationRepository;
import com.jobpilot.application.repository.InMemoryApplicationRepository;
import com.jobpilot.application.service.ApplicationMaterialStore;

/**
 * E.7-D1 实施 C 的就绪性测试（<b>不含</b>跨实例实测）。
 *
 * <p>可验证的三层：
 * <ol>
 *   <li><b>调用顺序</b>：{@code approve} 必须先请求行锁、再读/写审批（用记录型替身证明）；</li>
 *   <li><b>锁失败即失败关闭</b>：锁抛异常 → 不产生任何审批（不吞异常继续写）；</li>
 *   <li><b>静态契约</b>：锁 SQL 为 {@code SELECT ... FOR UPDATE} 且带 {@code user_id}；
 *       JDBC 审批与审计共用 {@link JdbcTemplate}；{@code approve} 标注 {@code @Transactional}。</li>
 * </ol>
 *
 * <p><b>真实跨实例并发（两进程/两连接同时批准）无法在本环境验证 → BLOCKED</b>，
 * 不得以本类测试替代。
 */
class ApprovalConcurrencyReadinessTest {

    private static final long USER = 71L;

    private static final long APP = 81L;

    private static final Instant NOW = Instant.parse("2026-11-29T12:00:00Z");

    /** 记录调用顺序的替身：验证"先锁后写"。 */
    static class RecordingRepository extends InMemoryApprovalRepository {
        final List<String> calls = new ArrayList<>();
        boolean lockFails = false;

        @Override
        public void lockApplicationForApproval(long userId, long applicationId) {
            calls.add("lock:" + userId + ":" + applicationId);
            if (lockFails) {
                throw new IllegalStateException("simulated lock failure");
            }
        }

        @Override
        public synchronized Approval insert(Approval approval) {
            calls.add("insert");
            return super.insert(approval);
        }
    }

    private RecordingRepository approvals;

    private ApplicationMaterialStore store;

    private long applicationId;

    private ApprovalService service;

    @BeforeEach
    void setUp() {
        approvals = new RecordingRepository();
        store = new ApplicationMaterialStore(Clock.fixed(NOW, ZoneOffset.UTC));
        InMemoryApplicationRepository applications = new InMemoryApplicationRepository();
        applicationId = applications.insert(new ApplicationRepository.NewApplication(
                USER, 9L, null, ApplicationStatus.DRAFTED,
                ApplicationEnums.Source.MANUAL, null)).id();
        service = new ApprovalService(approvals, new ApprovalAuditLog(Clock.fixed(NOW, ZoneOffset.UTC)),
                applications, store, Clock.fixed(NOW, ZoneOffset.UTC));
    }

    private ApplicationVersion version() {
        return store.appendVersion(USER, applicationId, ApplicationVersionKind.RESUME, "正文",
                ApplicationVersionCause.CREATE, "manual-create");
    }

    @Test
    @DisplayName("批准先取行锁、再插入审批（顺序可证，不是\"先写后锁\"）")
    void approveLocksBeforeInserting() {
        ApplicationVersion version = version();

        service.approve(USER, applicationId,
                new ApprovalService.ApproveCommand(version.id(), null));

        assertThat(approvals.calls).hasSize(2);
        assertThat(approvals.calls.get(0)).isEqualTo("lock:" + USER + ":" + applicationId);
        assertThat(approvals.calls.get(1)).isEqualTo("insert");
    }

    @Test
    @DisplayName("行锁失败 → 批准失败关闭：零审批落库、异常如实抛出")
    void lockFailureIsFailClosed() {
        ApplicationVersion version = version();
        approvals.lockFails = true;

        assertThatThrownBy(() -> service.approve(USER, applicationId,
                new ApprovalService.ApproveCommand(version.id(), null)))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("simulated lock failure");

        assertThat(approvals.size(USER)).isZero();
        assertThat(approvals.calls).containsExactly("lock:" + USER + ":" + applicationId);
    }

    @Test
    @DisplayName("幂等命中同样先锁：并发下不会跳过临界区直接返回旧审批")
    void idempotentPathAlsoLocks() {
        ApplicationVersion version = version();
        service.approve(USER, applicationId,
                new ApprovalService.ApproveCommand(version.id(), null));
        approvals.calls.clear();

        service.approve(USER, applicationId,
                new ApprovalService.ApproveCommand(version.id(), null));

        assertThat(approvals.calls).containsExactly("lock:" + USER + ":" + applicationId);
        assertThat(approvals.size(USER)).isEqualTo(1);
    }

    @Test
    @DisplayName("静态契约：approve 标注 @Transactional（锁与写入同一事务边界的前提）")
    void approveIsTransactional() throws Exception {
        var method = ApprovalService.class.getMethod(
                "approve", long.class, long.class, ApprovalService.ApproveCommand.class);
        assertThat(method.getAnnotation(Transactional.class)).isNotNull();
        assertThat(method.getAnnotation(Transactional.class).rollbackFor())
                .contains(Exception.class);
    }

    @Test
    @DisplayName("静态契约：JDBC 审批与审计适配器都依赖同一个 JdbcTemplate（共用 DataSource 的前提）")
    void jdbcAdaptersShareJdbcTemplate() {
        assertThat(firstParameterType(JdbcApprovalRepository.class)).isEqualTo(JdbcTemplate.class);
        assertThat(firstParameterType(JdbcApprovalAuditRepository.class))
                .isEqualTo(JdbcTemplate.class);
    }

    @Test
    @DisplayName("静态契约：锁 SQL 是对 applications 的 FOR UPDATE，带 user_id 且不锁全表")
    void lockSqlIsScopedToTenantRow() {
        assertThat(JdbcApprovalRepository.LOCK_APPLICATION_SQL)
                .containsIgnoringCase("FOR UPDATE")
                .contains("FROM applications")
                .contains("user_id = ?")
                .contains("id = ?");
        // 两个占位符：user_id + id（不是无条件全表锁）
        assertThat(JdbcApprovalRepository.LOCK_APPLICATION_SQL.split("\\?", -1).length - 1)
                .isEqualTo(2);
    }

    private static Class<?> firstParameterType(Class<?> type) {
        for (Constructor<?> constructor : type.getConstructors()) {
            Class<?>[] parameters = constructor.getParameterTypes();
            if (parameters.length > 0) {
                return parameters[0];
            }
        }
        throw new IllegalStateException("没有可用构造器：" + type);
    }
}
