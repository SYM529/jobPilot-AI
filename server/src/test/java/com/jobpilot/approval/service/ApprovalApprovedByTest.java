package com.jobpilot.approval.service;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Arrays;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import com.jobpilot.approval.domain.Approval;
import com.jobpilot.approval.repository.ApprovalAuditRepository;
import com.jobpilot.approval.repository.InMemoryApprovalRepository;
import com.jobpilot.application.domain.ApplicationEnums;
import com.jobpilot.application.domain.ApplicationStatus;
import com.jobpilot.application.domain.ApplicationVersion;
import com.jobpilot.application.domain.ApplicationVersionCause;
import com.jobpilot.application.domain.ApplicationVersionKind;
import com.jobpilot.application.repository.ApplicationRepository;
import com.jobpilot.application.service.ApplicationMaterialStore;
import com.jobpilot.application.repository.InMemoryApplicationRepository;

/**
 * E.7-D 实施 A 的审批测试：{@code approvedBy} 只由服务端认证身份写入、
 * 命令对象不接受该字段、消费/作废保留批准人、审计只追加。
 *
 * <p>纯内存测试（不依赖数据库）。SQL 侧的 {@code approved_by} 写入与
 * 外键校验需 MySQL 环境，标 BLOCKED。
 */
class ApprovalApprovedByTest {

    private static final long USER = 21L;

    private static final long OTHER = 22L;

    private static final long JOB = 5L;

    private static final Instant NOW = Instant.parse("2026-11-29T09:00:00Z");

    private InMemoryApprovalRepository approvals;

    private ApprovalAuditLog auditLog;

    private ApplicationMaterialStore store;

    private long applicationId;

    private ApprovalService service;

    @BeforeEach
    void setUp() {
        approvals = new InMemoryApprovalRepository();
        auditLog = new ApprovalAuditLog(Clock.fixed(NOW, ZoneOffset.UTC));
        store = new ApplicationMaterialStore(Clock.fixed(NOW, ZoneOffset.UTC));
        InMemoryApplicationRepository applications = new InMemoryApplicationRepository();
        applicationId = applications.insert(new ApplicationRepository.NewApplication(
                USER, JOB, null, ApplicationStatus.DRAFTED,
                ApplicationEnums.Source.MANUAL, null)).id();
        service = new ApprovalService(approvals, auditLog, applications, store,
                Clock.fixed(NOW, ZoneOffset.UTC));
    }

    private ApplicationVersion version(String content) {
        return store.appendVersion(USER, applicationId, ApplicationVersionKind.RESUME, content,
                ApplicationVersionCause.USER_EDIT, "manual-edit");
    }

    @Test
    @DisplayName("批准时 approvedBy = 服务端认证用户（非 null，且等于 userId）")
    void approveWritesServerSideApprover() {
        ApplicationVersion version = version("第一版正文");

        Approval approval = service.approve(USER, applicationId,
                new ApprovalService.ApproveCommand(version.id(), null));

        assertThat(approval.approvedBy()).isEqualTo(USER);
        assertThat(approvals.findByIdAndUserId(approval.id(), USER).orElseThrow().approvedBy())
                .isEqualTo(USER);
    }

    @Test
    @DisplayName("命令对象没有批准人字段：客户端在结构上无法指定 approvedBy")
    void approveCommandHasNoApproverField() {
        assertThat(Arrays.stream(ApprovalService.ApproveCommand.class.getRecordComponents())
                .map(component -> component.getName()))
                .containsExactly("versionId", "expiresAt")
                .doesNotContain("approvedBy", "userId");
    }

    @Test
    @DisplayName("消费后批准人保留（不被清空/改写），状态为 consumed")
    void consumeKeepsApprover() {
        ApplicationVersion version = version("第一版正文");
        Approval approval = service.approve(USER, applicationId,
                new ApprovalService.ApproveCommand(version.id(), null));

        Approval consumed = service.consume(USER, approval.id(),
                new ApprovalService.ConsumeCommand(version.id(), version.contentHash()));

        assertThat(consumed.approvedBy()).isEqualTo(USER);
        assertThat(consumed.consumedAt()).isEqualTo(NOW);
    }

    @Test
    @DisplayName("作废后批准人保留（审计主体不因状态流转丢失）")
    void voidKeepsApprover() {
        ApplicationVersion version = version("第一版正文");
        Approval approval = service.approve(USER, applicationId,
                new ApprovalService.ApproveCommand(version.id(), null));

        Approval voided = service.voidApproval(USER, approval.id());

        assertThat(voided.approvedBy()).isEqualTo(USER);
        assertThat(voided.status().dbValue()).isEqualTo("voided");
    }

    @Test
    @DisplayName("审计只追加：批准 + 消费后两条记录，首条内容不被后续动作改写")
    void auditIsAppendOnly() {
        ApplicationVersion version = version("第一版正文");
        Approval approval = service.approve(USER, applicationId,
                new ApprovalService.ApproveCommand(version.id(), null));
        ApprovalAuditRepository.Entry first = auditLog.forApproval(USER, approval.id()).get(0);

        service.consume(USER, approval.id(),
                new ApprovalService.ConsumeCommand(version.id(), version.contentHash()));

        var trail = auditLog.forApproval(USER, approval.id());
        assertThat(trail).hasSize(2);
        assertThat(trail.get(0)).isEqualTo(first);
        assertThat(trail.get(0).action()).isEqualTo(ApprovalAuditRepository.ACTION_APPROVAL_REQUEST);
        assertThat(trail.get(1).action()).isEqualTo(ApprovalAuditRepository.ACTION_APPROVAL_CONSUME);
        assertThat(trail).allSatisfy(entry -> {
            assertThat(entry.contentHash()).isEqualTo(version.contentHash());
            // 审计不含正文：只有哈希与动作，没有材料内容
            assertThat(entry.reason()).isNull();
        });
    }

    @Test
    @DisplayName("其他用户的批准人是他们自己，不会写成当前调用者")
    void approverIsAlwaysTheAuthenticatedOwner() {
        // 用 OTHER 自己的服务栈验证（跨用户访问另有 404 测试覆盖）
        InMemoryApplicationRepository apps = new InMemoryApplicationRepository();
        long otherAppId = apps.insert(new ApplicationRepository.NewApplication(
                OTHER, JOB, null, ApplicationStatus.DRAFTED,
                ApplicationEnums.Source.MANUAL, null)).id();
        ApplicationMaterialStore otherStore = new ApplicationMaterialStore(
                Clock.fixed(NOW, ZoneOffset.UTC));
        ApplicationVersion otherVersion = otherStore.appendVersion(
                OTHER, otherAppId, ApplicationVersionKind.RESUME, "他人正文",
                ApplicationVersionCause.CREATE, "manual-create");
        ApprovalService otherService = new ApprovalService(
                new InMemoryApprovalRepository(), new ApprovalAuditLog(Clock.fixed(NOW, ZoneOffset.UTC)),
                apps, otherStore, Clock.fixed(NOW, ZoneOffset.UTC));

        Approval approval = otherService.approve(OTHER, otherAppId,
                new ApprovalService.ApproveCommand(otherVersion.id(), null));

        assertThat(approval.approvedBy()).isEqualTo(OTHER);
        assertThat(approval.approvedBy()).isNotEqualTo(USER);
    }
}
