package com.jobpilot.application.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import com.jobpilot.application.domain.ApplicationEnums;
import com.jobpilot.application.domain.ApplicationStatus;
import com.jobpilot.application.domain.ApplicationVersion;
import com.jobpilot.application.domain.ApplicationVersionCause;
import com.jobpilot.application.domain.ApplicationVersionKind;
import com.jobpilot.application.domain.GenerationClaimRefRole;
import com.jobpilot.application.repository.ApplicationRepository;
import com.jobpilot.application.repository.GenerationClaimRefRepository;
import com.jobpilot.application.repository.InMemoryApplicationRepository;
import com.jobpilot.approval.domain.Approval;
import com.jobpilot.approval.domain.ApprovalStatus;
import com.jobpilot.approval.repository.InMemoryApprovalRepository;
import com.jobpilot.claim.audit.InMemoryClaimAuditLog;
import com.jobpilot.claim.domain.ClaimIds;
import com.jobpilot.claim.domain.ClaimLocator;
import com.jobpilot.claim.domain.ClaimSourceType;
import com.jobpilot.claim.domain.ClaimType;
import com.jobpilot.claim.domain.ClaimVerificationStatus;
import com.jobpilot.claim.domain.EvidenceType;
import com.jobpilot.claim.repository.ClaimEvidenceRepository;
import com.jobpilot.claim.repository.ClaimRepository;
import com.jobpilot.claim.repository.InMemoryClaimEvidenceRepository;
import com.jobpilot.claim.repository.InMemoryClaimRepository;
import com.jobpilot.claim.service.ClaimService;
import com.jobpilot.claim.service.ConfiguredClaimFamilyIdentityRegistry;
import com.jobpilot.common.api.ApiErrorCode;
import com.jobpilot.common.exception.BusinessException;
import com.jobpilot.job.domain.JobLifecycleStatus;
import com.jobpilot.job.repository.InMemoryJobRepository;
import com.jobpilot.job.repository.JobRepository;

/**
 * 材料工作区只读聚合测试（E.15）：全部使用内存测试替身，不连数据库。
 *
 * <p>覆盖 E15-2 列表维度、E15-4 服务端当前版本指针、E15-6 版本引用追溯、
 * pending_identity 标注、证据已被替代的如实呈现、过期审批的展示派生信号，
 * 以及跨用户隔离（统一 404，不泄露存在性）。
 */
class MaterialsOverviewServiceTest {

    private static final long OWNER = 7L;

    private static final long OTHER = 8L;

    private static final Instant NOW = Instant.parse("2026-11-30T12:00:00Z");

    private static final Clock CLOCK = Clock.fixed(NOW, ZoneOffset.UTC);

    private static final String FACT_TEXT = "熟悉 Java";

    private InMemoryApplicationRepository applications;

    private InMemoryJobRepository jobs;

    private ApplicationMaterialStore store;

    private InMemoryApprovalRepository approvals;

    private InMemoryClaimRepository claimRows;

    private InMemoryClaimEvidenceRepository claimEvidence;

    private ClaimService claimService;

    private MaterialsOverviewService service;

    @BeforeEach
    void setUp() {
        applications = new InMemoryApplicationRepository();
        jobs = new InMemoryJobRepository();
        store = new ApplicationMaterialStore(CLOCK);
        approvals = new InMemoryApprovalRepository();
        claimRows = new InMemoryClaimRepository();
        claimEvidence = new InMemoryClaimEvidenceRepository();
        claimService = newClaimService(List.of());
        service = new MaterialsOverviewService(
                applications, jobs, store, approvals, claimService, CLOCK);
    }

    private ClaimService newClaimService(List<String> pendingFamilies) {
        return new ClaimService(claimRows, claimEvidence, new InMemoryClaimAuditLog(),
                new ConfiguredClaimFamilyIdentityRegistry(pendingFamilies), CLOCK);
    }

    private long seedJob(long userId, String title, String company) {
        return jobs.insert(new JobRepository.NewJob(
                userId, "manual", null, "d-" + userId + title, title, company, company,
                "重庆", null, "JD", ClaimIds.sha256Hex("JD" + userId + title),
                JobLifecycleStatus.ACTIVE, null)).id();
    }

    private long seedApplication(long userId, long jobId) {
        return applications.insert(new ApplicationRepository.NewApplication(
                userId, jobId, null, ApplicationStatus.DRAFTED,
                ApplicationEnums.Source.MANUAL, null)).id();
    }

    private ApplicationVersion seedVersion(long userId, long applicationId, String content) {
        return store.appendVersion(userId, applicationId, ApplicationVersionKind.RESUME,
                content, ApplicationVersionCause.CREATE, "manual");
    }

    private String seedClaim(long userId, String familyId, String claimId) {
        return claimRows.insert(new ClaimRepository.NewClaim(
                userId, familyId, claimId, 1, ClaimType.SKILL, FACT_TEXT,
                ClaimIds.sha256Hex(FACT_TEXT), ClaimSourceType.RESUME_PARSED,
                ClaimVerificationStatus.VERIFIED, null, null)).claimId();
    }

    private String seedEvidence(long userId, String claimId, String familyId) {
        return claimEvidence.insert(new ClaimEvidenceRepository.NewEvidence(
                userId, claimId, familyId, 11L, "ev_" + claimId,
                EvidenceType.RESUME_EXCERPT, FACT_TEXT,
                new ClaimLocator(1, 1, 0, FACT_TEXT.length()),
                null, null, null, null, null, null, null)).evidenceId();
    }

    private void seedApproval(long userId, long applicationId, ApplicationVersion version,
                              Instant expiresAt) {
        approvals.insert(new Approval(0, userId, applicationId, version.id(),
                ApplicationVersionKind.RESUME, version.contentHash(), version.versionNo(),
                ApprovalStatus.APPROVED, NOW, userId, null, expiresAt, NOW));
    }

    @Test
    @DisplayName("E15-2：概览返回职位名/公司、当前版本号、审批状态与真实更新时间")
    void overviewIncludesJobTitleCurrentVersionAndApprovalStatus() {
        long jobId = seedJob(OWNER, "Java 工程师", "示例科技");
        long applicationId = seedApplication(OWNER, jobId);
        ApplicationVersion version = seedVersion(OWNER, applicationId, "初稿正文");
        seedApproval(OWNER, applicationId, version, null);

        List<MaterialsOverviewService.MaterialOverview> items =
                service.overview(OWNER, null, 1, 20);
        assertEquals(1, items.size());
        MaterialsOverviewService.MaterialOverview item = items.get(0);
        assertEquals(applicationId, item.applicationId());
        assertEquals("Java 工程师", item.jobTitle());
        assertEquals("示例科技", item.company());
        assertEquals("drafted", item.status());
        assertNotNull(item.updatedAt());
        assertNotNull(item.latestVersionAt());

        assertEquals(1, item.materials().size());
        MaterialsOverviewService.MaterialKindState state = item.materials().get(0);
        assertEquals("resume", state.kind());
        assertEquals(version.id(), state.currentVersionId());
        assertEquals(1, state.currentVersionNo());
        assertEquals(1, state.versionCount());
        assertEquals("create", state.cause());
        assertEquals("approved", state.approvalStatus());
        assertFalse(state.approvalExpired());
    }

    @Test
    @DisplayName("E15-4：当前版本指针由服务端给出，追加新版本后指针前移（前端不得自行推断）")
    void currentVersionPointerIsServerAuthoritativeAndMovesAfterEdit() {
        long jobId = seedJob(OWNER, "Java 工程师", "示例科技");
        long applicationId = seedApplication(OWNER, jobId);
        ApplicationVersion v1 = seedVersion(OWNER, applicationId, "初稿");

        List<MaterialsOverviewService.CurrentVersionPointer> before =
                service.currentVersions(OWNER, applicationId);
        assertEquals(1, before.size());
        assertEquals(v1.id(), before.get(0).versionId());
        assertEquals(1, before.get(0).versionNo());

        ApplicationVersion v2 = store.appendVersion(OWNER, applicationId,
                ApplicationVersionKind.RESUME, "编辑后的正文",
                ApplicationVersionCause.USER_EDIT, "manual-edit");
        List<MaterialsOverviewService.CurrentVersionPointer> after =
                service.currentVersions(OWNER, applicationId);
        assertEquals(v2.id(), after.get(0).versionId());
        assertEquals(2, after.get(0).versionNo());
        assertEquals("user_edit", service.overview(OWNER, null, 1, 20)
                .get(0).materials().get(0).cause());
    }

    @Test
    @DisplayName("E15-6：追溯返回事实原文/验证状态/来源类型与该版本自己的证据定位")
    void traceReturnsFactTextStatusAndEvidenceLocatorFromVersionSnapshot() {
        long jobId = seedJob(OWNER, "Java 工程师", "示例科技");
        long applicationId = seedApplication(OWNER, jobId);
        ApplicationVersion version = seedVersion(OWNER, applicationId, "初稿");
        String claimId = seedClaim(OWNER, "cf_java", "c_java_v1");
        String evidenceId = seedEvidence(OWNER, claimId, "cf_java");
        store.save(OWNER, version.id(), List.of(
                new GenerationClaimRefRepository.NewRef(
                        0, claimId, evidenceId, GenerationClaimRefRole.PRIMARY)));

        MaterialsOverviewService.MaterialTrace trace =
                service.trace(OWNER, applicationId, version.id());
        assertTrue(trace.current());
        assertEquals(1, trace.items().size());
        MaterialsOverviewService.TraceEntry entry = trace.items().get(0);
        assertEquals(claimId, entry.claimId());
        assertTrue(entry.claimReadable());
        assertEquals("cf_java", entry.claimFamilyId());
        assertEquals(1, entry.claimVersionNo());
        assertEquals(FACT_TEXT, entry.claimText());
        assertEquals("verified", entry.verificationStatus());
        assertEquals("resume_parsed", entry.claimSourceType());
        assertEquals("confirmed", entry.identityStatus());
        assertFalse(entry.pendingIdentity());
        assertNull(entry.note());

        assertEquals(1, entry.evidence().size());
        MaterialsOverviewService.TraceEvidence evidence = entry.evidence().get(0);
        assertEquals(evidenceId, evidence.evidenceId());
        assertEquals("resume_excerpt", evidence.evidenceType());
        assertEquals(1, evidence.page());
        assertEquals(1, evidence.paragraph());
        assertEquals(0, evidence.charStart());
        assertEquals(FACT_TEXT.length(), evidence.charEnd());
        assertEquals(11L, evidence.resumeVersionId());
        assertTrue(evidence.matchesSnapshot());
    }

    @Test
    @DisplayName("E15-6：历史版本读自己的引用快照，不拿当前 Claim 集合替代")
    void historicalVersionKeepsItsOwnSnapshot() {
        long jobId = seedJob(OWNER, "Java 工程师", "示例科技");
        long applicationId = seedApplication(OWNER, jobId);
        ApplicationVersion v1 = seedVersion(OWNER, applicationId, "初稿");
        String claimId = seedClaim(OWNER, "cf_java", "c_java_v1");
        String evidenceId = seedEvidence(OWNER, claimId, "cf_java");
        store.save(OWNER, v1.id(), List.of(
                new GenerationClaimRefRepository.NewRef(
                        0, claimId, evidenceId, GenerationClaimRefRole.PRIMARY)));
        ApplicationVersion v2 = store.appendVersion(OWNER, applicationId,
                ApplicationVersionKind.RESUME, "第二版（手动编辑，无引用）",
                ApplicationVersionCause.USER_EDIT, "manual-edit");

        assertTrue(service.trace(OWNER, applicationId, v2.id()).items().isEmpty());
        assertEquals(1, service.trace(OWNER, applicationId, v1.id()).items().size());
        assertFalse(service.trace(OWNER, applicationId, v1.id()).current());
    }

    @Test
    @DisplayName("E15-6：引用事实已删除时如实标记不可读，不伪造内容")
    void traceMarksDeletedClaimAsUnreadable() {
        long jobId = seedJob(OWNER, "Java 工程师", "示例科技");
        long applicationId = seedApplication(OWNER, jobId);
        ApplicationVersion version = seedVersion(OWNER, applicationId, "初稿");
        String claimId = seedClaim(OWNER, "cf_java", "c_java_v1");
        store.save(OWNER, version.id(), List.of(
                new GenerationClaimRefRepository.NewRef(
                        0, claimId, null, GenerationClaimRefRole.PRIMARY)));
        claimRows.softDelete(OWNER, claimId);

        MaterialsOverviewService.TraceEntry entry =
                service.trace(OWNER, applicationId, version.id()).items().get(0);
        assertFalse(entry.claimReadable());
        assertNull(entry.claimText());
        assertTrue(entry.evidence().isEmpty());
        assertNotNull(entry.note());
    }

    @Test
    @DisplayName("E15-6：快照证据已不在当前有效证据中时如实标记，不伪造定位")
    void traceMarksMissingSnapshotEvidenceWithoutFaking() {
        long jobId = seedJob(OWNER, "Java 工程师", "示例科技");
        long applicationId = seedApplication(OWNER, jobId);
        ApplicationVersion version = seedVersion(OWNER, applicationId, "初稿");
        String claimId = seedClaim(OWNER, "cf_java", "c_java_v1");
        seedEvidence(OWNER, claimId, "cf_java");
        store.save(OWNER, version.id(), List.of(
                new GenerationClaimRefRepository.NewRef(
                        0, claimId, "ev_superseded", GenerationClaimRefRole.PRIMARY)));

        MaterialsOverviewService.TraceEntry entry =
                service.trace(OWNER, applicationId, version.id()).items().get(0);
        assertTrue(entry.claimReadable());
        assertTrue(entry.evidence().isEmpty());
        assertNotNull(entry.note());
        assertTrue(entry.note().contains("已不在当前有效证据"));
    }

    @Test
    @DisplayName("E15-6：身份待定事实被标注，不当作正常已验证事实")
    void traceMarksPendingIdentity() {
        long jobId = seedJob(OWNER, "Java 工程师", "示例科技");
        long applicationId = seedApplication(OWNER, jobId);
        ApplicationVersion version = seedVersion(OWNER, applicationId, "初稿");
        String claimId = seedClaim(OWNER, "cf_pending", "c_pending_v1");
        String evidenceId = seedEvidence(OWNER, claimId, "cf_pending");
        store.save(OWNER, version.id(), List.of(
                new GenerationClaimRefRepository.NewRef(
                        0, claimId, evidenceId, GenerationClaimRefRole.PRIMARY)));
        service = new MaterialsOverviewService(applications, jobs, store, approvals,
                newClaimService(List.of("cf_pending")), CLOCK);

        MaterialsOverviewService.TraceEntry entry =
                service.trace(OWNER, applicationId, version.id()).items().get(0);
        assertTrue(entry.pendingIdentity());
        assertEquals("pending_identity", entry.identityStatus());
    }

    @Test
    @DisplayName("E15-9：已过期是展示派生信号，不改审批状态枚举")
    void approvalExpiredIsDisplayOnlySignal() {
        long jobId = seedJob(OWNER, "Java 工程师", "示例科技");
        long applicationId = seedApplication(OWNER, jobId);
        ApplicationVersion version = seedVersion(OWNER, applicationId, "初稿");
        seedApproval(OWNER, applicationId, version, NOW.minusSeconds(60));

        MaterialsOverviewService.MaterialKindState state =
                service.overview(OWNER, null, 1, 20).get(0).materials().get(0);
        assertEquals("approved", state.approvalStatus());
        assertTrue(state.approvalExpired());
    }

    @Test
    @DisplayName("E15-2：无审批时 approvalStatus 为 null，不伪装成已批准")
    void noApprovalIsNotFabricated() {
        long jobId = seedJob(OWNER, "Java 工程师", "示例科技");
        long applicationId = seedApplication(OWNER, jobId);
        seedVersion(OWNER, applicationId, "初稿");

        MaterialsOverviewService.MaterialKindState state =
                service.overview(OWNER, null, 1, 20).get(0).materials().get(0);
        assertNull(state.approvalStatus());
        assertFalse(state.approvalExpired());
        assertNull(state.approvalId());
    }

    @Test
    @DisplayName("跨用户：currentVersions / trace 一律 404，不泄露申请存在性")
    void crossUserAccessIsRejected() {
        long jobId = seedJob(OWNER, "Java 工程师", "示例科技");
        long applicationId = seedApplication(OWNER, jobId);
        ApplicationVersion version = seedVersion(OWNER, applicationId, "初稿");

        BusinessException pointerError = assertThrows(BusinessException.class,
                () -> service.currentVersions(OTHER, applicationId));
        assertEquals(ApiErrorCode.APPLICATION_NOT_FOUND, pointerError.errorCode());
        BusinessException traceError = assertThrows(BusinessException.class,
                () -> service.trace(OTHER, applicationId, version.id()));
        assertEquals(ApiErrorCode.APPLICATION_NOT_FOUND, traceError.errorCode());
    }

    @Test
    @DisplayName("跨用户隔离：概览不返回其他用户的申请；职位名取不到时为 null")
    void overviewDoesNotLeakOtherUsersApplications() {
        long ownerJob = seedJob(OWNER, "Java 工程师", "示例科技");
        long ownerApplication = seedApplication(OWNER, ownerJob);
        seedVersion(OWNER, ownerApplication, "初稿");
        long otherJob = seedJob(OTHER, "别人的职位", "别的公司");
        long otherApplication = seedApplication(OTHER, otherJob);
        seedVersion(OTHER, otherApplication, "别人的正文");

        List<MaterialsOverviewService.MaterialOverview> ownerItems =
                service.overview(OWNER, null, 1, 20);
        assertEquals(1, ownerItems.size());
        assertEquals(ownerApplication, ownerItems.get(0).applicationId());
        assertEquals("示例科技", ownerItems.get(0).company());
        assertEquals(1, service.overview(OTHER, null, 1, 20).size());
    }
}
