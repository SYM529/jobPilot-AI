package com.jobpilot.application.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import com.jobpilot.application.domain.Application;
import com.jobpilot.application.domain.ApplicationEnums;
import com.jobpilot.application.domain.ApplicationStatus;
import com.jobpilot.application.domain.ApplicationVersionCause;
import com.jobpilot.application.domain.ApplicationVersionKind;
import com.jobpilot.application.repository.ApplicationRepository;
import com.jobpilot.application.repository.InMemoryApplicationProgressAuditLog;
import com.jobpilot.application.repository.InMemoryApplicationRepository;
import com.jobpilot.approval.repository.InMemoryApprovalRepository;
import com.jobpilot.approval.service.ApprovalAuditLog;
import com.jobpilot.common.api.ApiErrorCode;
import com.jobpilot.common.exception.BusinessException;

/**
 * 申请跟踪服务测试（E.16）：内存测试替身，不连数据库。
 *
 * <p>覆盖：用户隔离、终态保护、重复投递拒绝、未来时间拒绝、来源固定
 * {@code user_reported}（客户端无法指定 platform_verified）、completed/failed/
 * withdrawn 列语义、非法 event、时间线排序 / 空时间线 / 派生事件与审计互斥、
 * 跨用户隔离。
 */
class ApplicationTrackingServiceTest {

    private static final long OWNER = 7L;

    private static final long OTHER = 8L;

    private static final Instant NOW = Instant.parse("2026-11-30T12:00:00Z");

    private static final Clock CLOCK = Clock.fixed(NOW, ZoneOffset.UTC);

    private InMemoryApplicationRepository applications;

    private com.jobpilot.application.service.ApplicationMaterialStore store;

    private ApplicationTrackingService service;

    @BeforeEach
    void setUp() {
        applications = new InMemoryApplicationRepository();
        store = new com.jobpilot.application.service.ApplicationMaterialStore(CLOCK);
        service = new ApplicationTrackingService(
                applications, store,
                new InMemoryApprovalRepository(),
                new ApprovalAuditLog(CLOCK),
                new InMemoryApplicationProgressAuditLog(),
                CLOCK);
    }

    private long jobSequence = 100;

    private long seedApplication(long userId) {
        return applications.insert(new ApplicationRepository.NewApplication(
                userId, ++jobSequence, null, ApplicationStatus.DRAFTED,
                ApplicationEnums.Source.MANUAL, null)).id();
    }

    private ApplicationTrackingService.ReportResult report(
            long userId, long applicationId, String event, Instant appliedAt, String note) {
        return service.report(userId, applicationId,
                new ApplicationTrackingService.ReportCommand(event, appliedAt, note));
    }

    @Test
    @DisplayName("E16-4：报告已投递写 applied_at + user_reported + note，不改申请状态")
    void reportDeliveredWritesDeliveryColumnsWithoutChangingStatus() {
        long applicationId = seedApplication(OWNER);
        Instant reported = NOW.minusSeconds(3600);

        ApplicationTrackingService.ReportResult result =
                report(OWNER, applicationId, "delivered", reported, "已在平台 A 投递");
        assertEquals(ApplicationStatus.DRAFTED, result.after().status());
        assertEquals(reported, result.after().appliedAt());
        assertEquals("user_reported", result.after().completionSource().dbValue());
        assertEquals("已在平台 A 投递", result.after().completionNote());
        assertNull(result.after().failureReason());

        Application row = applications.findByIdAndUserId(applicationId, OWNER).orElseThrow();
        assertEquals(reported, row.appliedAt());
        assertEquals(ApplicationStatus.DRAFTED, row.status());
    }

    @Test
    @DisplayName("E16-10：重复投递拒绝（不覆盖用户先前的投递记录），终态保护")
    void duplicateDeliveryAndTerminalStatesRejected() {
        long applicationId = seedApplication(OWNER);
        report(OWNER, applicationId, "delivered", NOW.minusSeconds(60), null);

        BusinessException duplicate = assertBusiness(() ->
                report(OWNER, applicationId, "delivered", NOW, "再来一次"));
        assertEquals(ApiErrorCode.BUSINESS_ERROR, duplicate.errorCode());
        // 原记录未被覆盖
        Application row = applications.findByIdAndUserId(applicationId, OWNER).orElseThrow();
        assertEquals(NOW.minusSeconds(60), row.appliedAt());

        report(OWNER, applicationId, "completed", null, "已结束");
        for (String event : new String[] {"delivered", "completed", "failed", "withdrawn"}) {
            BusinessException terminal = assertBusiness(() ->
                    report(OWNER, applicationId, event, null, "x"));
            assertEquals(ApiErrorCode.BUSINESS_ERROR, terminal.errorCode());
        }
        // 终态未被改写
        assertEquals(ApplicationStatus.COMPLETED,
                applications.findByIdAndUserId(applicationId, OWNER).orElseThrow().status());
    }

    @Test
    @DisplayName("E16-4：completed 回填 status + user_reported；failed 记 failure_reason；withdrawn 记备注")
    void terminalOutcomeColumnSemanticsFollowFrozenDesign() {
        long completed = seedApplication(OWNER);
        ApplicationTrackingService.ReportResult done =
                report(OWNER, completed, "completed", null, "流程结束");
        assertEquals(ApplicationStatus.COMPLETED, done.after().status());
        assertEquals("user_reported", done.after().completionSource().dbValue());
        assertEquals("流程结束", done.after().completionNote());
        assertNull(done.after().failureReason());

        long failed = seedApplication(OWNER);
        ApplicationTrackingService.ReportResult fail =
                report(OWNER, failed, "failed", null, "平台提示简历不匹配");
        assertEquals(ApplicationStatus.FAILED, fail.after().status());
        assertEquals("平台提示简历不匹配", fail.after().failureReason());
        assertNull(fail.after().completionSource());
        assertNull(fail.after().completionNote());

        long withdrawn = seedApplication(OWNER);
        ApplicationTrackingService.ReportResult quit =
                report(OWNER, withdrawn, "withdrawn", null, "不再考虑该岗位");
        assertEquals(ApplicationStatus.WITHDRAWN, quit.after().status());
        assertEquals("不再考虑该岗位", quit.after().completionNote());
        assertNull(quit.after().completionSource());
    }

    @Test
    @DisplayName("E16-10：非法 event / 未来时间 / 超长备注 → 40001；跨用户 → 40409")
    void invalidInputAndCrossUserRejected() {
        long applicationId = seedApplication(OWNER);

        assertEquals(ApiErrorCode.INVALID_ARGUMENT,
                assertBusiness(() -> report(OWNER, applicationId, "offer", null, null)).errorCode());
        assertEquals(ApiErrorCode.INVALID_ARGUMENT, assertBusiness(() ->
                report(OWNER, applicationId, "delivered", NOW.plusSeconds(60), null)).errorCode());
        assertEquals(ApiErrorCode.INVALID_ARGUMENT, assertBusiness(() ->
                report(OWNER, applicationId, "delivered", null, "x".repeat(2001))).errorCode());
        assertEquals(ApiErrorCode.INVALID_ARGUMENT, assertBusiness(() ->
                report(OWNER, applicationId, "failed", null, "x".repeat(513))).errorCode());

        assertEquals(ApiErrorCode.APPLICATION_NOT_FOUND,
                assertBusiness(() -> report(OTHER, applicationId, "delivered", null, null))
                        .errorCode());
        assertEquals(ApiErrorCode.APPLICATION_NOT_FOUND,
                assertBusiness(() -> service.timeline(OTHER, applicationId)).errorCode());
    }

    @Test
    @DisplayName("E16-8：时间线含创建/版本/用户报告事件且按时间升序；审计与派生互斥")
    void timelineSortedAndDerivedOnlyWhenAuditMissing() {
        long applicationId = seedApplication(OWNER);
        applications.rowsPutDirect(applicationId, replacedCreatedAt(
                applications.findByIdAndUserId(applicationId, OWNER).orElseThrow(),
                NOW.minusSeconds(7200)));
        store.appendVersion(OWNER, applicationId, ApplicationVersionKind.RESUME,
                "初稿", ApplicationVersionCause.CREATE, "manual");
        report(OWNER, applicationId, "delivered", NOW.minusSeconds(3600), "已投递");

        List<ApplicationTrackingService.TimelineEvent> events =
                service.timeline(OWNER, applicationId);
        assertEquals(3, events.size());
        for (int i = 1; i < events.size(); i++) {
            assertTrue(Instant.parse(events.get(i - 1).time())
                    .compareTo(Instant.parse(events.get(i).time())) <= 0);
        }
        assertEquals("application_created", events.get(0).type());
        assertEquals("material_version", events.get(1).type());
        assertEquals("progress_reported", events.get(2).type());
        assertEquals("user_reported", events.get(2).source());
        assertFalse(events.get(2).derived());

        // 审计存在时不生成派生事件（不重复展示同一事实）
        long second = seedApplication(OWNER);
        report(OWNER, second, "completed", null, "结束");
        List<ApplicationTrackingService.TimelineEvent> secondEvents =
                service.timeline(OWNER, second);
        long outcomeEvents = secondEvents.stream()
                .filter(event -> "progress_reported".equals(event.type()))
                .count();
        assertEquals(1, outcomeEvents);
        assertFalse(secondEvents.get(secondEvents.size() - 1).derived());
    }

    @Test
    @DisplayName("E16-9：审计不可用（内存丢失）时由真实列值派生并显式标注 derived=true")
    void derivedEventsShownWhenAuditLost() {
        long applicationId = seedApplication(OWNER);
        report(OWNER, applicationId, "delivered", NOW.minusSeconds(60), "已投递");
        // 模拟重启：换一个全新的（空的）进展审计
        service = new ApplicationTrackingService(
                applications,
                new com.jobpilot.application.service.ApplicationMaterialStore(CLOCK),
                new InMemoryApprovalRepository(),
                new ApprovalAuditLog(CLOCK),
                new InMemoryApplicationProgressAuditLog(),
                CLOCK);

        List<ApplicationTrackingService.TimelineEvent> events =
                service.timeline(OWNER, applicationId);
        ApplicationTrackingService.TimelineEvent derived = events.stream()
                .filter(event -> "progress_reported".equals(event.type()))
                .findFirst().orElseThrow();
        assertTrue(derived.derived());
        assertTrue(derived.detail().contains("未经平台验证"));
        assertTrue(derived.detail().contains("派生"));
    }

    @Test
    @DisplayName("E16-8：空时间线（无版本、无报告）至少包含真实的申请创建事件")
    void emptyTimelineStillShowsCreation() {
        long applicationId = seedApplication(OWNER);
        List<ApplicationTrackingService.TimelineEvent> events =
                service.timeline(OWNER, applicationId);
        assertEquals(1, events.size());
        assertEquals("application_created", events.get(0).type());
        assertNotNull(events.get(0).time());
        assertEquals("system", events.get(0).source());
    }

    private BusinessException assertBusiness(Runnable action) {
        try {
            action.run();
            throw new AssertionError("预期抛出 BusinessException");
        } catch (BusinessException expected) {
            return expected;
        }
    }

    /** 替身只读 createdAt 构造一行（时间线排序测试用）。 */
    private Application replacedCreatedAt(Application row, Instant createdAt) {
        return new Application(row.id(), row.userId(), row.jobId(), row.resumeVersionId(),
                row.status(), row.appliedAt(), row.source(), row.completionSource(),
                row.completionNote(), row.failureReason(), row.notes(),
                createdAt, row.updatedAt(), row.deletedAt());
    }
}
