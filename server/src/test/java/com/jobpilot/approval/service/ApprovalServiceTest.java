package com.jobpilot.approval.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import com.jobpilot.approval.domain.Approval;
import com.jobpilot.approval.domain.ApprovalStatus;
import com.jobpilot.approval.repository.ApprovalAuditRepository;
import com.jobpilot.approval.repository.InMemoryApprovalRepository;
import com.jobpilot.application.domain.ApplicationStatus;
import com.jobpilot.application.domain.ApplicationVersion;
import com.jobpilot.application.domain.ApplicationVersionCause;
import com.jobpilot.application.domain.ApplicationVersionKind;
import com.jobpilot.application.repository.ApplicationRepository;
import com.jobpilot.application.repository.InMemoryApplicationRepository;
import com.jobpilot.application.service.ApplicationMaterialStore;
import com.jobpilot.common.api.ApiErrorCode;
import com.jobpilot.common.exception.BusinessException;

/**
 * 人工审批服务测试（E.6-C）。
 *
 * <p>覆盖：正确用户批准正确版本 / 跨用户拒绝 / 内容变更后旧审批失效 /
 * 重复消费拒绝 / 并发消费只成功一次 / 过期与哈希不一致拒绝 /
 * 审批不改变申请生命周期 / 审计完整 / 新批准取代旧批准。
 */
class ApprovalServiceTest {

    private static final long USER = 7L;

    private static final long OTHER = 8L;

    private static final Instant NOW = Instant.parse("2026-11-29T08:00:00Z");

    /** 可推进的时钟：让"过期"断言确定可复现。 */
    static final class MutableClock extends Clock {
        private Instant instant;

        MutableClock(Instant instant) {
            this.instant = instant;
        }

        void advance(Duration duration) {
            instant = instant.plus(duration);
        }

        @Override
        public ZoneId getZone() {
            return ZoneOffset.UTC;
        }

        @Override
        public Clock withZone(ZoneId zone) {
            return this;
        }

        @Override
        public Instant instant() {
            return instant;
        }
    }

    private InMemoryApplicationRepository applications;

    private InMemoryApprovalRepository approvals;

    private ApprovalAuditLog auditLog;

    private ApplicationMaterialStore store;

    private MutableClock clock;

    private ApprovalService service;

    private long applicationId;

    private ApplicationVersion v1;

    @BeforeEach
    void setUp() {
        applications = new InMemoryApplicationRepository();
        approvals = new InMemoryApprovalRepository();
        clock = new MutableClock(NOW);
        auditLog = new ApprovalAuditLog(clock);
        store = new ApplicationMaterialStore(clock);
        service = new ApprovalService(approvals, auditLog, applications, store, clock);

        applicationId = applications.insert(new ApplicationRepository.NewApplication(
                USER, 1L, null, ApplicationStatus.DRAFTED,
                com.jobpilot.application.domain.ApplicationEnums.Source.MANUAL, null)).id();
        v1 = store.appendVersion(USER, applicationId, ApplicationVersionKind.RESUME,
                "第一版简历正文", ApplicationVersionCause.CREATE, "manual-create");
    }

    private Approval approve(long versionId) {
        return service.approve(USER, applicationId,
                new ApprovalService.ApproveCommand(versionId, null));
    }

    // ------------------------------------------------------------------
    // 批准：绑定与幂等
    // ------------------------------------------------------------------

    @Test
    @DisplayName("① 正确用户批准正确版本：绑定确切 versionId + contentHash + versionNo")
    void approveBindsExactVersionAndHash() {
        Approval approval = approve(v1.id());

        assertThat(approval.status()).isEqualTo(ApprovalStatus.APPROVED);
        assertThat(approval.applicationId()).isEqualTo(applicationId);
        assertThat(approval.applicationVersionId()).isEqualTo(v1.id());
        assertThat(approval.contentHash()).isEqualTo(v1.contentHash()).hasSize(64);
        assertThat(approval.contentType()).isEqualTo(ApplicationVersionKind.RESUME);
        assertThat(approval.versionNo()).isEqualTo(v1.versionNo());
        assertThat(approval.consumedAt()).isNull();
        assertThat(approval.approvedAt()).isEqualTo(NOW);
        // 审计：request 一条
        assertThat(service.auditTrail(USER, approval.id()))
                .extracting(ApprovalAuditRepository.Entry::action)
                .containsExactly(ApprovalAuditRepository.ACTION_APPROVAL_REQUEST);
    }

    @Test
    @DisplayName("空正文版本不能批准：42216，不产生审批记录")
    void rejectBlankContentVersion() {
        ApplicationVersion blank = store.appendVersion(USER, applicationId,
                ApplicationVersionKind.RESUME, "   ", ApplicationVersionCause.USER_EDIT,
                "manual-edit");

        assertThatThrownBy(() -> approve(blank.id()))
                .isInstanceOf(BusinessException.class)
                .satisfies(ex -> assertThat(((BusinessException) ex).errorCode())
                        .isEqualTo(ApiErrorCode.APPROVAL_EMPTY_CONTENT));
        assertThat(service.listForApplication(USER, applicationId)).isEmpty();
    }

    @Test
    @DisplayName("② 同版本重复批准幂等：不重复创建、不重复审计")
    void approveIsIdempotentForSameVersion() {
        Approval first = approve(v1.id());
        Approval second = approve(v1.id());

        assertThat(second.id()).isEqualTo(first.id());
        assertThat(approvals.size(USER)).isEqualTo(1);
        assertThat(service.auditTrail(USER, first.id())).hasSize(1);
    }

    @Test
    @DisplayName("③ 有效期早于当前时间：40001 拒绝（不允许创建即过期）")
    void pastExpiryRejected() {        assertThatThrownBy(() -> service.approve(USER, applicationId,
                new ApprovalService.ApproveCommand(v1.id(), NOW.minusSeconds(60))))
                .isInstanceOf(BusinessException.class)
                .satisfies(ex -> assertThat(((BusinessException) ex).errorCode())
                        .isEqualTo(ApiErrorCode.INVALID_ARGUMENT));
        assertThat(approvals.size(USER)).isZero();
    }

    // ------------------------------------------------------------------
    // 跨用户
    // ------------------------------------------------------------------

    @Test
    @DisplayName("④ 跨用户批准拒绝：他人申请 40409；版本不属于该申请 40410")
    void crossUserApproveRejected() {
        assertThatThrownBy(() -> service.approve(OTHER, applicationId,
                new ApprovalService.ApproveCommand(v1.id(), null)))
                .isInstanceOf(BusinessException.class)
                .satisfies(ex -> assertThat(((BusinessException) ex).errorCode())
                        .isEqualTo(ApiErrorCode.APPLICATION_NOT_FOUND));

        // 版本属于他人申请：OWNER 用 OTHER 的版本
        long otherApp = applications.insert(new ApplicationRepository.NewApplication(
                OTHER, 2L, null, ApplicationStatus.DRAFTED,
                com.jobpilot.application.domain.ApplicationEnums.Source.MANUAL, null)).id();
        ApplicationVersion otherVersion = store.appendVersion(
                OTHER, otherApp, ApplicationVersionKind.RESUME, "他人正文", ApplicationVersionCause.CREATE, "manual-create");
        assertThatThrownBy(() -> service.approve(USER, applicationId,
                new ApprovalService.ApproveCommand(otherVersion.id(), null)))
                .isInstanceOf(BusinessException.class)
                .satisfies(ex -> assertThat(((BusinessException) ex).errorCode())
                        .isEqualTo(ApiErrorCode.APPLICATION_VERSION_NOT_FOUND));
    }

    @Test
    @DisplayName("⑤ 跨用户读取/消费/作废一律 40411（不泄露存在性）")
    void crossUserReadConsumeVoidRejected() {
        Approval approval = approve(v1.id());

        assertThatThrownBy(() -> service.detail(OTHER, approval.id()))
                .isInstanceOf(BusinessException.class)
                .satisfies(ex -> assertThat(((BusinessException) ex).errorCode())
                        .isEqualTo(ApiErrorCode.APPROVAL_NOT_FOUND));
        assertThatThrownBy(() -> service.consume(OTHER, approval.id(),
                new ApprovalService.ConsumeCommand(v1.id(), v1.contentHash())))
                .isInstanceOf(BusinessException.class)
                .satisfies(ex -> assertThat(((BusinessException) ex).errorCode())
                        .isEqualTo(ApiErrorCode.APPROVAL_NOT_FOUND));
        assertThatThrownBy(() -> service.voidApproval(OTHER, approval.id()))
                .isInstanceOf(BusinessException.class);
        assertThatThrownBy(() -> service.auditTrail(OTHER, approval.id()))
                .isInstanceOf(BusinessException.class);
        // 原审批不受影响
        assertThat(service.detail(USER, approval.id()).status())
                .isEqualTo(ApprovalStatus.APPROVED);
    }

    // ------------------------------------------------------------------
    // 内容变更 / 取代
    // ------------------------------------------------------------------

    @Test
    @DisplayName("⑥ 内容变更后旧审批失效：新版本存在时旧审批消费 → 42210")
    void contentChangeInvalidatesOldApproval() {
        ApplicationVersion v2 = store.appendVersion(USER, applicationId,
                ApplicationVersionKind.RESUME, "第二版正文", ApplicationVersionCause.USER_EDIT, "manual-edit");
        Approval approvedOnV2 = approve(v2.id());
        // 用户继续修改 → v3
        ApplicationVersion v3 = store.appendVersion(USER, applicationId,
                ApplicationVersionKind.RESUME, "第三版正文", ApplicationVersionCause.USER_EDIT, "manual-edit");
        assertThat(v3.versionNo()).isGreaterThan(v2.versionNo());

        assertThatThrownBy(() -> service.consume(USER, approvedOnV2.id(),
                new ApprovalService.ConsumeCommand(v2.id(), v2.contentHash())))
                .isInstanceOf(BusinessException.class)
                .satisfies(ex -> assertThat(((BusinessException) ex).errorCode())
                        .isEqualTo(ApiErrorCode.APPROVAL_SUPERSEDED));
        // 审批未被消费（仍可用状态机路径区分）
        assertThat(service.detail(USER, approvedOnV2.id()).status())
                .isEqualTo(ApprovalStatus.APPROVED);
    }

    @Test
    @DisplayName("⑦ 新批准取代旧批准：同材料类型旧 APPROVED 自动作废并留审计")
    void newApprovalVoidsPreviousOne() {
        Approval first = approve(v1.id());
        ApplicationVersion v2 = store.appendVersion(USER, applicationId,
                ApplicationVersionKind.RESUME, "第二版正文", ApplicationVersionCause.USER_EDIT, "manual-edit");
        Approval second = approve(v2.id());

        assertThat(service.detail(USER, first.id()).status()).isEqualTo(ApprovalStatus.VOIDED);
        assertThat(service.detail(USER, second.id()).status()).isEqualTo(ApprovalStatus.APPROVED);
        assertThat(service.auditTrail(USER, first.id()))
                .extracting(ApprovalAuditRepository.Entry::reason)
                .contains("superseded_by_new_approval");
        // 旧审批消费 → 40910（已作废）
        assertThatThrownBy(() -> service.consume(USER, first.id(),
                new ApprovalService.ConsumeCommand(v1.id(), v1.contentHash())))
                .isInstanceOf(BusinessException.class)
                .satisfies(ex -> assertThat(((BusinessException) ex).errorCode())
                        .isEqualTo(ApiErrorCode.APPROVAL_STATE_CONFLICT));
    }

    // ------------------------------------------------------------------
    // 消费：单次、并发、过期、哈希
    // ------------------------------------------------------------------

    @Test
    @DisplayName("⑧ 正常消费：status=CONSUMED、consumedAt 非空、审计含 approval_consume")
    void consumeSucceedsOnce() {
        Approval approval = approve(v1.id());
        Approval consumed = service.consume(USER, approval.id(),
                new ApprovalService.ConsumeCommand(v1.id(), v1.contentHash()));

        assertThat(consumed.status()).isEqualTo(ApprovalStatus.CONSUMED);
        assertThat(consumed.consumedAt()).isEqualTo(NOW);
        assertThat(service.auditTrail(USER, approval.id()))
                .extracting(ApprovalAuditRepository.Entry::action)
                .containsExactly(ApprovalAuditRepository.ACTION_APPROVAL_REQUEST,
                        ApprovalAuditRepository.ACTION_APPROVAL_CONSUME);
    }

    @Test
    @DisplayName("⑨ 重复消费拒绝：40910，且审计记录拒绝原因")
    void repeatConsumeRejected() {
        Approval approval = approve(v1.id());
        service.consume(USER, approval.id(),
                new ApprovalService.ConsumeCommand(v1.id(), v1.contentHash()));

        assertThatThrownBy(() -> service.consume(USER, approval.id(),
                new ApprovalService.ConsumeCommand(v1.id(), v1.contentHash())))
                .isInstanceOf(BusinessException.class)
                .satisfies(ex -> assertThat(((BusinessException) ex).errorCode())
                        .isEqualTo(ApiErrorCode.APPROVAL_STATE_CONFLICT));
        assertThat(service.auditTrail(USER, approval.id()))
                .extracting(ApprovalAuditRepository.Entry::reason)
                .contains("not_consumable:consumed");
    }

    @Test
    @DisplayName("⑩ 并发消费：双线程只成功一次，另一次 40910")
    void concurrentConsumeOnlyOneSucceeds() throws Exception {
        Approval approval = approve(v1.id());
        int threads = 2;
        CountDownLatch ready = new CountDownLatch(threads);
        CountDownLatch start = new CountDownLatch(1);
        AtomicInteger success = new AtomicInteger();
        AtomicInteger conflict = new AtomicInteger();
        List<Throwable> unexpected = new ArrayList<>();
        ExecutorService pool = Executors.newFixedThreadPool(threads);
        try {
            for (int index = 0; index < threads; index++) {
                pool.submit(() -> {
                    ready.countDown();
                    try {
                        start.await();
                        service.consume(USER, approval.id(),
                                new ApprovalService.ConsumeCommand(v1.id(), v1.contentHash()));
                        success.incrementAndGet();
                    } catch (BusinessException ex) {
                        if (ex.errorCode() == ApiErrorCode.APPROVAL_STATE_CONFLICT) {
                            conflict.incrementAndGet();
                        } else {
                            synchronized (unexpected) {
                                unexpected.add(ex);
                            }
                        }
                    } catch (Throwable ex) {
                        synchronized (unexpected) {
                            unexpected.add(ex);
                        }
                    }
                });
            }
            assertThat(ready.await(5, TimeUnit.SECONDS)).isTrue();
            start.countDown();
            pool.shutdown();
            assertThat(pool.awaitTermination(10, TimeUnit.SECONDS)).isTrue();
        } finally {
            pool.shutdownNow();
        }

        assertThat(unexpected).isEmpty();
        assertThat(success.get()).isEqualTo(1);
        assertThat(conflict.get()).isEqualTo(1);
        // 只消费一次：审计里 approval_consume 恰好一条
        assertThat(service.auditTrail(USER, approval.id()).stream()
                .filter(entry -> ApprovalAuditRepository.ACTION_APPROVAL_CONSUME.equals(entry.action()))
                .count()).isEqualTo(1);
    }

    @Test
    @DisplayName("⑩a（E.10-C / N-1 重写）并发批准当前版本与非当前版本：只有当前版本成功，"
            + "非当前版本 42210 且不产生任何审批行")
    void concurrentApproveDifferentVersionsLeavesSingleApproved() throws Exception {
        ApplicationVersion v2 = store.appendVersion(USER, applicationId,
                ApplicationVersionKind.RESUME, "第二版正文", ApplicationVersionCause.USER_EDIT, "manual-edit");
        ApplicationVersion v3 = store.appendVersion(USER, applicationId,
                ApplicationVersionKind.RESUME, "第三版正文", ApplicationVersionCause.USER_EDIT, "manual-edit");

        int threads = 2;
        CountDownLatch ready = new CountDownLatch(threads);
        CountDownLatch start = new CountDownLatch(1);
        List<Throwable> unexpected = new ArrayList<>();
        List<Long> approvalIds = java.util.Collections.synchronizedList(new ArrayList<>());
        ExecutorService pool = Executors.newFixedThreadPool(threads);
        try {
            for (long versionId : new long[] {v2.id(), v3.id()}) {
                pool.submit(() -> {
                    ready.countDown();
                    try {
                        start.await();
                        approvalIds.add(service.approve(USER, applicationId,
                                new ApprovalService.ApproveCommand(versionId, null)).id());
                    } catch (Throwable ex) {
                        synchronized (unexpected) {
                            unexpected.add(ex);
                        }
                    }
                });
            }
            assertThat(ready.await(5, TimeUnit.SECONDS)).isTrue();
            start.countDown();
            pool.shutdown();
            assertThat(pool.awaitTermination(10, TimeUnit.SECONDS)).isTrue();
        } finally {
            pool.shutdownNow();
        }

        // E.10-C / N-1 裁决：非当前版本（v2）不再允许创建审批 → 恰好一个 42210，
        // 与线程启动顺序无关（v3 在进入并发前就已存在，v2 必然不是当前版本）。
        assertThat(unexpected).hasSize(1);
        assertThat(unexpected.get(0))
                .isInstanceOf(BusinessException.class)
                .satisfies(ex -> assertThat(((BusinessException) ex).errorCode())
                        .isEqualTo(ApiErrorCode.APPROVAL_SUPERSEDED));

        // 只有当前版本（v3）产生审批，且只有一条
        assertThat(approvalIds).hasSize(1);
        // 核心不变量：同申请同材料类型下 APPROVED 至多（此处恰好）一条
        List<Approval> approved = approvals.findApprovedByApplicationAndKind(
                USER, applicationId, "resume");
        assertThat(approved).hasSize(1);
        assertThat(approved.get(0).versionNo()).isEqualTo(v3.versionNo());
        // 非当前版本没有留下死行（旧实现会在这里插入一条永远无法消费的 APPROVED）
        assertThat(approvals.findByUserId(USER)).hasSize(1);
        // 没有任何"被取代作废"发生：v2 从未被批准，不存在可作废的有效批准
        assertThat(auditLog.forUser(USER).stream()
                .filter(entry -> ApprovalAuditRepository.ACTION_APPROVAL_VOID.equals(entry.action()))
                .count()).isZero();
        // 拒绝被留痕：独立事件 approval_reject，reason 前缀 not_current_version
        assertThat(auditLog.forUser(USER).stream()
                .filter(entry -> ApprovalAuditRepository.ACTION_APPROVAL_REJECT.equals(entry.action()))
                .filter(entry -> entry.reason() != null
                        && entry.reason().startsWith("not_current_version"))
                .count()).isEqualTo(1);
    }

    @Test
    @DisplayName("⑪ 过期审批拒绝：42209（即使内容未变、哈希一致）")
    void expiredApprovalRejected() {        Approval approval = service.approve(USER, applicationId,
                new ApprovalService.ApproveCommand(v1.id(), NOW.plusSeconds(60)));
        clock.advance(Duration.ofSeconds(61));

        assertThatThrownBy(() -> service.consume(USER, approval.id(),
                new ApprovalService.ConsumeCommand(v1.id(), v1.contentHash())))
                .isInstanceOf(BusinessException.class)
                .satisfies(ex -> assertThat(((BusinessException) ex).errorCode())
                        .isEqualTo(ApiErrorCode.APPROVAL_EXPIRED));
        assertThat(service.auditTrail(USER, approval.id()))
                .extracting(ApprovalAuditRepository.Entry::reason)
                .contains("expired");
    }

    @Test
    @DisplayName("⑫ 哈希不一致 / 版本不一致：42208（审批只授权确切内容）")
    void contentMismatchRejected() {
        Approval approval = approve(v1.id());

        assertThatThrownBy(() -> service.consume(USER, approval.id(),
                new ApprovalService.ConsumeCommand(v1.id(), "0".repeat(64))))
                .isInstanceOf(BusinessException.class)
                .satisfies(ex -> assertThat(((BusinessException) ex).errorCode())
                        .isEqualTo(ApiErrorCode.APPROVAL_CONTENT_MISMATCH));

        // 版本 id 不一致（拿另一个版本 id 冒充）
        ApplicationVersion other = store.appendVersion(USER, applicationId,
                ApplicationVersionKind.COVER, "求职信正文", ApplicationVersionCause.USER_EDIT, "manual-edit");
        assertThatThrownBy(() -> service.consume(USER, approval.id(),
                new ApprovalService.ConsumeCommand(other.id(), v1.contentHash())))
                .isInstanceOf(BusinessException.class)
                .satisfies(ex -> assertThat(((BusinessException) ex).errorCode())
                        .isEqualTo(ApiErrorCode.APPROVAL_CONTENT_MISMATCH));
    }

    @Test
    @DisplayName("⑬ 撤销后消费：40910；撤销可重复？否（40910）")
    void voidThenConsumeRejected() {
        Approval approval = approve(v1.id());
        Approval voided = service.voidApproval(USER, approval.id());
        assertThat(voided.status()).isEqualTo(ApprovalStatus.VOIDED);

        assertThatThrownBy(() -> service.consume(USER, approval.id(),
                new ApprovalService.ConsumeCommand(v1.id(), v1.contentHash())))
                .isInstanceOf(BusinessException.class)
                .satisfies(ex -> assertThat(((BusinessException) ex).errorCode())
                        .isEqualTo(ApiErrorCode.APPROVAL_STATE_CONFLICT));
        assertThatThrownBy(() -> service.voidApproval(USER, approval.id()))
                .isInstanceOf(BusinessException.class)
                .satisfies(ex -> assertThat(((BusinessException) ex).errorCode())
                        .isEqualTo(ApiErrorCode.APPROVAL_STATE_CONFLICT));
    }

    // ------------------------------------------------------------------
    // 审批 ≠ 执行
    // ------------------------------------------------------------------

    @Test
    @DisplayName("⑭ 审批不改变申请生命周期：批准与消费前后 status/notes/createdAt 不变、appliedAt 仍空")
    void approvalDoesNotChangeApplicationLifecycle() {
        var before = applications.findByIdAndUserId(applicationId, USER).orElseThrow();

        Approval approval = approve(v1.id());
        service.consume(USER, approval.id(),
                new ApprovalService.ConsumeCommand(v1.id(), v1.contentHash()));

        var after = applications.findByIdAndUserId(applicationId, USER).orElseThrow();
        assertThat(after.status()).isEqualTo(ApplicationStatus.DRAFTED);
        assertThat(after.status()).isEqualTo(before.status());
        assertThat(after.notes()).isEqualTo(before.notes());
        assertThat(after.createdAt()).isEqualTo(before.createdAt());
        // 批准 ≠ 投递：appliedAt 始终为空（系统没有投递能力）
        assertThat(after.appliedAt()).isNull();
    }

    @Test
    @DisplayName("⑮ 批准→作废→再批准：40911 拒绝、只有一条记录、拒绝审计留痕（E.7-F-F-B 重定义）")
    void auditTrailIsComplete() {
        Approval first = approve(v1.id());
        service.voidApproval(USER, first.id());

        // 第二次批准同一版本必须被**明确拒绝**：不是 500、不是静默成功、不是新建记录
        assertThatThrownBy(() -> approve(v1.id()))
                .isInstanceOf(BusinessException.class)
                .satisfies(ex -> assertThat(((BusinessException) ex).errorCode())
                        .isEqualTo(ApiErrorCode.APPROVAL_VERSION_ALREADY_TERMINAL));

        // 不存在第二条审批记录，原记录仍为 VOIDED（状态不被本次拒绝改动）
        assertThat(approvals.findByUserId(USER)).hasSize(1);
        assertThat(service.detail(USER, first.id()).status()).isEqualTo(ApprovalStatus.VOIDED);

        // 原审批审计：request + void（user_revoked）+ 重批被拒（同一审批的历史完整保留）
        List<ApprovalAuditRepository.Entry> trail = new ArrayList<>(service.auditTrail(USER, first.id()));
        assertThat(trail).extracting(ApprovalAuditRepository.Entry::action)
                .containsExactly(ApprovalAuditRepository.ACTION_APPROVAL_REQUEST,
                        ApprovalAuditRepository.ACTION_APPROVAL_VOID,
                        ApprovalAuditRepository.ACTION_APPROVAL_REAPPROVAL_REJECTED);
        assertThat(trail.get(0).contentHash()).isEqualTo(v1.contentHash());
        assertThat(trail.get(1).reason()).isEqualTo("user_revoked");

        // 拒绝审计：独立事件类型，关联原审批并带齐申请/类型/版本/原状态
        assertThat(auditLog.forUser(USER))
                .filteredOn(entry -> ApprovalAuditRepository.ACTION_APPROVAL_REAPPROVAL_REJECTED
                        .equals(entry.action()))
                .hasSize(1)
                .allSatisfy(entry -> {
                    assertThat(entry.entityId()).isEqualTo(first.id());
                    assertThat(entry.reason())
                            .contains("originalStatus=voided")
                            .contains("contentType=resume")
                            .contains("versionNo=" + v1.versionNo())
                            .contains("applicationId=" + applicationId);
                });

        // 审计不含材料正文（拒绝事件的 contentHash 为 null，需容忍空值）
        assertThat(trail).allSatisfy(entry -> {
            assertThat(entry.contentHash() == null || !entry.contentHash().contains("正文")).isTrue();
            assertThat(entry.reason() == null || !entry.reason().contains("正文")).isTrue();
        });
    }

    @Test
    @DisplayName("⑰ CONSUMED 后重批：40911，不新建记录，状态不变")
    void reapproveConsumedVersionRejected() {
        Approval first = approve(v1.id());
        service.consume(USER, first.id(),
                new ApprovalService.ConsumeCommand(v1.id(), v1.contentHash()));

        assertThatThrownBy(() -> approve(v1.id()))
                .isInstanceOf(BusinessException.class)
                .satisfies(ex -> assertThat(((BusinessException) ex).errorCode())
                        .isEqualTo(ApiErrorCode.APPROVAL_VERSION_ALREADY_TERMINAL));

        assertThat(approvals.findByUserId(USER)).hasSize(1);
        assertThat(service.detail(USER, first.id()).status()).isEqualTo(ApprovalStatus.CONSUMED);
        assertThat(auditLog.forUser(USER))
                .filteredOn(entry -> ApprovalAuditRepository.ACTION_APPROVAL_REAPPROVAL_REJECTED
                        .equals(entry.action()))
                .singleElement()
                .satisfies(entry -> assertThat(entry.reason()).contains("originalStatus=consumed"));
    }

    @Test
    @DisplayName("⑱ 重批被拒不得作废其他版本的 APPROVED（旧版本终态不牵连新版本）")
    void rejectedReapprovalKeepsOtherVersionApproved() {
        Approval first = approve(v1.id());
        ApplicationVersion v2 = store.appendVersion(USER, applicationId,
                ApplicationVersionKind.RESUME, "第二版正文", ApplicationVersionCause.USER_EDIT, "manual-edit");
        Approval second = approve(v2.id());
        assertThat(service.detail(USER, first.id()).status()).isEqualTo(ApprovalStatus.VOIDED);

        assertThatThrownBy(() -> approve(v1.id()))
                .isInstanceOf(BusinessException.class)
                .satisfies(ex -> assertThat(((BusinessException) ex).errorCode())
                        .isEqualTo(ApiErrorCode.APPROVAL_VERSION_ALREADY_TERMINAL));

        // 关键不变量：新版本的 APPROVED 不受影响，仍是唯一一条有效批准
        assertThat(service.detail(USER, second.id()).status()).isEqualTo(ApprovalStatus.APPROVED);
        assertThat(approvals.findByUserId(USER)).hasSize(2);
        assertThat(approvals.findApprovedByApplicationAndKind(USER, applicationId, "resume"))
                .hasSize(1);
    }

    @Test
    @DisplayName("⑲ 只有无任何历史审批行才允许创建（首次批准成功）")
    void firstApprovalCreatesRecord() {
        assertThat(approvals.findByUserId(USER)).isEmpty();

        Approval created = approve(v1.id());

        assertThat(created.status()).isEqualTo(ApprovalStatus.APPROVED);
        assertThat(approvals.findByUserId(USER)).hasSize(1);
    }

    @Test
    @DisplayName("⑯ 列表：只返回该申请的审批（新→旧），跨用户不可见")
    void listScopedToApplication() {
        approve(v1.id());
        ApplicationVersion coverVersion = store.appendVersion(USER, applicationId,
                ApplicationVersionKind.COVER, "求职信", ApplicationVersionCause.USER_EDIT, "manual-edit");
        approve(coverVersion.id());

        assertThat(service.listForApplication(USER, applicationId)).hasSize(2);
        assertThatThrownBy(() -> service.listForApplication(OTHER, applicationId))
                .isInstanceOf(BusinessException.class)
                .satisfies(ex -> assertThat(((BusinessException) ex).errorCode())
                        .isEqualTo(ApiErrorCode.APPLICATION_NOT_FOUND));
    }

    // ------------------------------------------------------------------
    // N-1（E.10-C）：只能批准当前版本
    // ------------------------------------------------------------------

    @Test
    @DisplayName("⑳a 当前版本（更旧版本存在）首次批准成功：绑定当前 versionNo")
    void approveCurrentVersionSucceedsEvenWithOlderVersions() {
        store.appendVersion(USER, applicationId, ApplicationVersionKind.RESUME,
                "第二版正文", ApplicationVersionCause.USER_EDIT, "manual-edit");
        ApplicationVersion v3 = store.appendVersion(USER, applicationId,
                ApplicationVersionKind.RESUME, "第三版正文", ApplicationVersionCause.USER_EDIT, "manual-edit");

        Approval approval = approve(v3.id());

        assertThat(approval.status()).isEqualTo(ApprovalStatus.APPROVED);
        assertThat(approval.applicationVersionId()).isEqualTo(v3.id());
        assertThat(approval.versionNo()).isEqualTo(v3.versionNo());
        assertThat(approvals.findByUserId(USER)).hasSize(1);
    }

    @Test
    @DisplayName("⑳b 非当前版本且从无审批行：42210 拒绝，不作废当前有效批准、不新增任何审批行")
    void approveNonCurrentVersionWithoutHistoryRejected() {
        // 造出缺陷前置：v2 为当前版本且有有效 APPROVED；v1 仍是"从无审批行"的更旧版本
        ApplicationVersion v2 = store.appendVersion(USER, applicationId,
                ApplicationVersionKind.RESUME, "第二版正文", ApplicationVersionCause.USER_EDIT, "manual-edit");
        Approval approvedForV2 = approve(v2.id());
        assertThat(approvedForV2.status()).isEqualTo(ApprovalStatus.APPROVED);

        // 批准更旧、且从未审批过的 v1 —— 修复前会作废 v2 的批准并插入一条死行
        assertThatThrownBy(() -> approve(v1.id()))
                .isInstanceOf(BusinessException.class)
                .satisfies(ex -> assertThat(((BusinessException) ex).errorCode())
                        .isEqualTo(ApiErrorCode.APPROVAL_SUPERSEDED));

        // ① 当前有效批准仍在（未被作废）
        assertThat(approvals.findApprovedByApplicationAndKind(USER, applicationId, "resume"))
                .singleElement()
                .satisfies(row -> {
                    assertThat(row.id()).isEqualTo(approvedForV2.id());
                    assertThat(row.versionNo()).isEqualTo(v2.versionNo());
                });
        // ② 没有新增任何审批行（尤其没有给 v1 插死行）
        assertThat(approvals.findByUserId(USER)).hasSize(1);
        // ③ 没有发生"被取代作废"
        assertThat(auditLog.forUser(USER).stream()
                .filter(entry -> ApprovalAuditRepository.ACTION_APPROVAL_VOID.equals(entry.action()))
                .count()).isZero();
        // ④ 拒绝被留痕：approval_reject + not_current_version，entityId=0（不冒充审批行）、
        //    载荷含申请与版本上下文、哈希为被拒版本自身的哈希
        List<ApprovalAuditRepository.Entry> rejects = auditLog.forUser(USER).stream()
                .filter(entry -> ApprovalAuditRepository.ACTION_APPROVAL_REJECT.equals(entry.action()))
                .filter(entry -> entry.reason() != null
                        && entry.reason().startsWith("not_current_version")
                        && entry.reason().contains("applicationId=" + applicationId)
                        && entry.reason().contains("targetVersionId=" + v1.id())
                        && entry.reason().contains("currentVersionNo=" + v2.versionNo()))
                .toList();
        assertThat(rejects)
                .singleElement()
                .satisfies(entry -> {
                    assertThat(entry.entityId()).isZero();
                    assertThat(entry.contentHash()).isEqualTo(v1.contentHash());
                });
        // ⑤ 有效批准仍然可用：消费成功（证明拒绝没有破坏它）
        Approval consumed = service.consume(USER, approvedForV2.id(),
                new ApprovalService.ConsumeCommand(v2.id(), v2.contentHash()));
        assertThat(consumed.status()).isEqualTo(ApprovalStatus.CONSUMED);
    }

    @Test
    @DisplayName("⑳c 非当前版本但已有终态审批行：仍按 40911（历史终态规则优先于 42210）")
    void terminalHistoryStillWinsOverNonCurrentRejection() {
        Approval first = approve(v1.id());
        service.voidApproval(USER, first.id());
        // 出现新版本 → v1 变成非当前版本，但它已有 VOIDED 行
        store.appendVersion(USER, applicationId, ApplicationVersionKind.RESUME,
                "第二版正文", ApplicationVersionCause.USER_EDIT, "manual-edit");

        assertThatThrownBy(() -> approve(v1.id()))
                .isInstanceOf(BusinessException.class)
                .satisfies(ex -> assertThat(((BusinessException) ex).errorCode())
                        .isEqualTo(ApiErrorCode.APPROVAL_VERSION_ALREADY_TERMINAL));
        // 仍在原记录上，未新建
        assertThat(approvals.findByUserId(USER)).hasSize(1);
    }
}
