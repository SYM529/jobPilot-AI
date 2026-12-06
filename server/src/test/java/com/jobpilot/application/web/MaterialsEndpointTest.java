package com.jobpilot.application.web;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.test.web.servlet.MockMvc;

import com.jobpilot.application.domain.ApplicationEnums;
import com.jobpilot.application.domain.ApplicationStatus;
import com.jobpilot.application.domain.ApplicationVersionCause;
import com.jobpilot.application.domain.ApplicationVersionKind;
import com.jobpilot.application.domain.GenerationClaimRefRole;
import com.jobpilot.application.repository.ApplicationRepository;
import com.jobpilot.application.repository.GenerationClaimRefRepository;
import com.jobpilot.application.repository.InMemoryApplicationRepository;
import com.jobpilot.application.service.ApplicationMaterialStore;
import com.jobpilot.application.service.MaterialsOverviewService;
import com.jobpilot.approval.domain.Approval;
import com.jobpilot.approval.domain.ApprovalStatus;
import com.jobpilot.approval.repository.InMemoryApprovalRepository;
import com.jobpilot.auth.AuthTestFixtures;
import com.jobpilot.auth.config.AuthProperties;
import com.jobpilot.auth.identity.SecurityContextCurrentUserProvider;
import com.jobpilot.auth.token.JwtCodec;
import com.jobpilot.auth.token.JwtKeyRegistry;
import com.jobpilot.claim.audit.InMemoryClaimAuditLog;
import com.jobpilot.claim.domain.ClaimIds;
import com.jobpilot.claim.domain.ClaimSourceType;
import com.jobpilot.claim.domain.ClaimType;
import com.jobpilot.claim.domain.ClaimVerificationStatus;
import com.jobpilot.claim.repository.ClaimRepository;
import com.jobpilot.claim.repository.InMemoryClaimEvidenceRepository;
import com.jobpilot.claim.repository.InMemoryClaimRepository;
import com.jobpilot.claim.service.ClaimFamilyIdentityRegistry;
import com.jobpilot.claim.service.ClaimService;
import com.jobpilot.claim.service.ConfiguredClaimFamilyIdentityRegistry;
import com.jobpilot.job.domain.JobLifecycleStatus;
import com.jobpilot.job.repository.InMemoryJobRepository;
import com.jobpilot.job.repository.JobRepository;
import com.jobpilot.user.service.CurrentUserProvider;

/**
 * 材料工作区只读端点 HTTP 测试（E.15）。
 *
 * <p>真实链路：Controller → MaterialsOverviewService → 内存测试替身仓储。
 * 覆盖匿名 401、跨用户 404、只读端点 200 结构与版本不存在 404；
 * 全程不连数据库、不启动 Docker。
 */
@WebMvcTest(
        controllers = {MaterialsController.class, ClaimUsageController.class},
        properties = {
                "app.auth.jwt.primary-kid=k1",
                "app.auth.jwt.keys.k1=ERERERERERERERERERERERERERERERERERERERERERE="
        })
@Import(MaterialsEndpointTest.Fixture.class)
class MaterialsEndpointTest {

    private static final long OWNER = 7L;

    private static final long OTHER = 8L;

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private JwtCodec jwtCodec;

    @Autowired
    private InMemoryApplicationRepository applications;

    @Autowired
    private InMemoryJobRepository jobs;

    @Autowired
    private ApplicationMaterialStore store;

    @Autowired
    private InMemoryClaimRepository claims;

    @Autowired
    private InMemoryApprovalRepository approvals;

    @BeforeEach
    void setUp() {
        applications.clear();
        jobs.clear();
        store.clear();
    }

    private String bearer(long userId) {
        return "Bearer " + jwtCodec.issue(userId);
    }

    private long[] seedApplicationWithVersion(long userId, String title) {
        long jobId = jobs.insert(new JobRepository.NewJob(
                userId, "manual", null, "d-" + userId + title, title, "示例科技", "示例科技",
                "重庆", null, "JD", ClaimIds.sha256Hex("JD" + userId + title),
                JobLifecycleStatus.ACTIVE, null)).id();
        long applicationId = applications.insert(new ApplicationRepository.NewApplication(
                userId, jobId, null, ApplicationStatus.DRAFTED,
                ApplicationEnums.Source.MANUAL, null)).id();
        long versionId = store.appendVersion(userId, applicationId,
                ApplicationVersionKind.RESUME, "初稿正文",
                ApplicationVersionCause.CREATE, "manual").id();
        return new long[]{applicationId, versionId};
    }

    @Test
    @DisplayName("匿名访问三个只读端点：401 40101")
    void anonymousRejected() throws Exception {
        mockMvc.perform(get("/api/v1/materials/overview"))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value(40101));
        mockMvc.perform(get("/api/v1/applications/1/current-versions"))
                .andExpect(status().isUnauthorized());
        mockMvc.perform(get("/api/v1/applications/1/versions/1/trace"))
                .andExpect(status().isUnauthorized());
    }

    @Test
    @DisplayName("E15-2：overview 200，返回职位名/公司/材料当前版本号")
    void overviewReturnsRealFields() throws Exception {
        seedApplicationWithVersion(OWNER, "Java 工程师");

        mockMvc.perform(get("/api/v1/materials/overview")
                        .header("Authorization", bearer(OWNER)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data[0].jobTitle").value("Java 工程师"))
                .andExpect(jsonPath("$.data[0].company").value("示例科技"))
                .andExpect(jsonPath("$.data[0].materials[0].kind").value("resume"))
                .andExpect(jsonPath("$.data[0].materials[0].currentVersionNo").value(1))
                .andExpect(jsonPath("$.data[0].materials[0].approvalStatus").isEmpty());
    }

    @Test
    @DisplayName("E15-4：current-versions 200，服务端下发当前版本指针")
    void currentVersionsReturnsPointer() throws Exception {
        long[] seeded = seedApplicationWithVersion(OWNER, "Java 工程师");

        mockMvc.perform(get("/api/v1/applications/" + seeded[0] + "/current-versions")
                        .header("Authorization", bearer(OWNER)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data[0].kind").value("resume"))
                .andExpect(jsonPath("$.data[0].versionId").value(seeded[1]))
                .andExpect(jsonPath("$.data[0].versionNo").value(1));
    }

    @Test
    @DisplayName("E15-6：trace 200，返回版本自身的引用追溯结构")
    void traceReturnsStructure() throws Exception {
        long[] seeded = seedApplicationWithVersion(OWNER, "Java 工程师");

        mockMvc.perform(get("/api/v1/applications/" + seeded[0]
                        + "/versions/" + seeded[1] + "/trace")
                        .header("Authorization", bearer(OWNER)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.applicationId").value(seeded[0]))
                .andExpect(jsonPath("$.data.versionId").value(seeded[1]))
                .andExpect(jsonPath("$.data.current").value(true))
                .andExpect(jsonPath("$.data.items").isArray());
    }

    @Test
    @DisplayName("跨用户：current-versions / trace 一律 404 40409（不泄露存在性）")
    void crossUserRejected() throws Exception {
        long[] seeded = seedApplicationWithVersion(OWNER, "Java 工程师");

        mockMvc.perform(get("/api/v1/applications/" + seeded[0] + "/current-versions")
                        .header("Authorization", bearer(OTHER)))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value(40409));
        mockMvc.perform(get("/api/v1/applications/" + seeded[0]
                        + "/versions/" + seeded[1] + "/trace")
                        .header("Authorization", bearer(OTHER)))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value(40409));
    }

    @Test
    @DisplayName("版本不存在：trace 404（版本归属校验，不伪造空追溯）")
    void missingVersionRejected() throws Exception {
        long[] seeded = seedApplicationWithVersion(OWNER, "Java 工程师");

        mockMvc.perform(get("/api/v1/applications/" + seeded[0]
                        + "/versions/999999/trace")
                        .header("Authorization", bearer(OWNER)))
                .andExpect(status().isNotFound());
    }

    @Test
    @DisplayName("status 参数非法：400 INVALID_ARGUMENT（不新增业务错误码）")
    void invalidStatusRejected() throws Exception {
        mockMvc.perform(get("/api/v1/materials/overview?status=not_a_status")
                        .header("Authorization", bearer(OWNER)))
                .andExpect(status().isBadRequest());
    }

    // ------------------------------------------------------------------
    // E.20-A：版本对比端点
    // ------------------------------------------------------------------

    /** 在既有种子上追加第 2 版（用户编辑），返回 {applicationId, v1Id, v2Id}。 */
    private long[] seedTwoResumeVersions(long userId, String title, String secondContent) {
        long[] seeded = seedApplicationWithVersion(userId, title);
        long second = store.appendVersion(userId, seeded[0], ApplicationVersionKind.RESUME,
                secondContent, ApplicationVersionCause.USER_EDIT, "manual").id();
        return new long[]{seeded[0], seeded[1], second};
    }

    @Test
    @DisplayName("版本对比：匿名 401（与其他只读端点同口径）")
    void diffAnonymousRejected() throws Exception {
        mockMvc.perform(get("/api/v1/applications/1/versions/1/diff"))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value(40101));
    }

    @Test
    @DisplayName("版本对比：省略 baseVersionId 时自动取同类型上一版，正文差异与统计正确")
    void diffAgainstPreviousVersion() throws Exception {
        long[] seeded = seedTwoResumeVersions(OWNER, "Java 工程师", "初稿正文\n新增第二行");

        mockMvc.perform(get("/api/v1/applications/" + seeded[0]
                        + "/versions/" + seeded[2] + "/diff")
                        .header("Authorization", bearer(OWNER)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.applicationId").value(seeded[0]))
                .andExpect(jsonPath("$.data.kind").value("resume"))
                .andExpect(jsonPath("$.data.base.versionNo").value(1))
                .andExpect(jsonPath("$.data.target.versionNo").value(2))
                .andExpect(jsonPath("$.data.contentChanged").value(true))
                .andExpect(jsonPath("$.data.contentHashEqual").value(false))
                .andExpect(jsonPath("$.data.addedLines").value(1))
                .andExpect(jsonPath("$.data.removedLines").value(0))
                .andExpect(jsonPath("$.data.unchangedLines").value(1))
                .andExpect(jsonPath("$.data.linesTruncated").value(false))
                .andExpect(jsonPath("$.data.referencesChanged").value(false))
                .andExpect(jsonPath("$.data.lines[0].type").value("unchanged"))
                .andExpect(jsonPath("$.data.lines[1].type").value("added"))
                .andExpect(jsonPath("$.data.lines[1].targetLineNo").value(2))
                .andExpect(jsonPath("$.data.lines[1].baseLineNo").doesNotExist());
    }

    @Test
    @DisplayName("版本对比：正文相同则 contentChanged=false 且哈希相等（不靠行差分替代哈希）")
    void diffSameContentNotChanged() throws Exception {
        long[] ids = seedTwoResumeVersions(OWNER, "Java 工程师", "初稿正文");

        mockMvc.perform(get("/api/v1/applications/" + ids[0]
                        + "/versions/" + ids[2] + "/diff")
                        .header("Authorization", bearer(OWNER)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.contentChanged").value(false))
                .andExpect(jsonPath("$.data.contentHashEqual").value(true))
                .andExpect(jsonPath("$.data.addedLines").value(0))
                .andExpect(jsonPath("$.data.removedLines").value(0))
                .andExpect(jsonPath("$.data.unchangedLines").value(1));
    }

    @Test
    @DisplayName("版本对比：首个版本无基准，返回 base=null + 说明，不把整篇正文当新增")
    void diffFirstVersionHasNoBase() throws Exception {
        long[] seeded = seedApplicationWithVersion(OWNER, "Java 工程师");

        mockMvc.perform(get("/api/v1/applications/" + seeded[0]
                        + "/versions/" + seeded[1] + "/diff")
                        .header("Authorization", bearer(OWNER)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.target.versionNo").value(1))
                .andExpect(jsonPath("$.data.note").isNotEmpty())
                .andExpect(jsonPath("$.data.contentChanged").value(false))
                .andExpect(jsonPath("$.data.addedLines").value(0))
                .andExpect(jsonPath("$.data.removedLines").value(0))
                .andExpect(jsonPath("$.data.lines").isEmpty());
    }

    @Test
    @DisplayName("版本对比：显式 baseVersionId 生效，返回指定基准")
    void diffExplicitBase() throws Exception {
        long[] seeded = seedTwoResumeVersions(OWNER, "Java 工程师", "初稿正文\n新增第二行");

        mockMvc.perform(get("/api/v1/applications/" + seeded[0]
                        + "/versions/" + seeded[2] + "/diff?baseVersionId=" + seeded[1])
                        .header("Authorization", bearer(OWNER)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.base.versionId").value(seeded[1]))
                .andExpect(jsonPath("$.data.addedLines").value(1));
    }

    @Test
    @DisplayName("版本对比：跨用户一律 404 40409（不泄露存在性）")
    void diffCrossUserRejected() throws Exception {
        long[] seeded = seedTwoResumeVersions(OWNER, "Java 工程师", "初稿正文\n新增第二行");

        mockMvc.perform(get("/api/v1/applications/" + seeded[0]
                        + "/versions/" + seeded[2] + "/diff")
                        .header("Authorization", bearer(OTHER)))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value(40409));
    }

    @Test
    @DisplayName("版本对比：版本不存在 404（不伪造空差异）")
    void diffMissingVersionRejected() throws Exception {
        long[] seeded = seedApplicationWithVersion(OWNER, "Java 工程师");

        mockMvc.perform(get("/api/v1/applications/" + seeded[0] + "/versions/999999/diff")
                        .header("Authorization", bearer(OWNER)))
                .andExpect(status().isNotFound());
    }

    @Test
    @DisplayName("版本对比：跨材料类型 400 40001（行号与引用不可比，不新增错误码）")
    void diffCrossKindRejected() throws Exception {
        long[] seeded = seedApplicationWithVersion(OWNER, "Java 工程师");
        long coverId = store.appendVersion(OWNER, seeded[0], ApplicationVersionKind.COVER,
                "求职信正文", ApplicationVersionCause.CREATE, "manual").id();

        mockMvc.perform(get("/api/v1/applications/" + seeded[0]
                        + "/versions/" + coverId + "/diff?baseVersionId=" + seeded[1])
                        .header("Authorization", bearer(OWNER)))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(40001));
    }

    @Test
    @DisplayName("版本对比：与自身对比 400 40001；baseVersionId 非法 400 40001")
    void diffSelfAndInvalidBaseRejected() throws Exception {
        long[] seeded = seedTwoResumeVersions(OWNER, "Java 工程师", "初稿正文\n新增第二行");

        mockMvc.perform(get("/api/v1/applications/" + seeded[0]
                        + "/versions/" + seeded[2] + "/diff?baseVersionId=" + seeded[2])
                        .header("Authorization", bearer(OWNER)))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(40001));

        mockMvc.perform(get("/api/v1/applications/" + seeded[0]
                        + "/versions/" + seeded[2] + "/diff?baseVersionId=0")
                        .header("Authorization", bearer(OWNER)))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(40001));
    }

    // ------------------------------------------------------------------
    // E.20-C：事实影响面端点
    // ------------------------------------------------------------------

    /** 种一条已核实事实（版本级 claimId）。 */
    private void seedClaim(long userId, String familyId, String claimId) {
        seedClaimVersion(userId, familyId, claimId, 1, null);
    }

    /**
     * E.20-E：种族内某版本的事实，返回其数据库 id。
     *
     * <p>领域不变量要求 {@code versionNo > 1} 必须指向上一版（{@code supersedesId}），
     * 因此多版本实例必须链式构造：v2.supersedesId = v1.id，v3.supersedesId = v2.id。
     */
    private long seedClaimVersion(long userId, String familyId, String claimId,
                                  int versionNo, Long supersedesId) {
        String text = "事实文本 " + claimId;
        return claims.insert(new ClaimRepository.NewClaim(userId, familyId, claimId, versionNo,
                ClaimType.SKILL, text, ClaimIds.sha256Hex(text), ClaimSourceType.USER_PROVIDED,
                ClaimVerificationStatus.VERIFIED, null, supersedesId)).id();
    }

    /** 给某材料版本挂一条引用快照（仓储层直写，等价生成时的绑定结果）。 */
    private void attachRef(long userId, long versionId, String claimId) {
        store.save(userId, versionId, List.of(
                new GenerationClaimRefRepository.NewRef(
                        0, claimId, null, GenerationClaimRefRole.PRIMARY)));
    }

    @Test
    @DisplayName("影响面：匿名 401（与其它只读端点同口径）")
    void usagesAnonymousRejected() throws Exception {
        mockMvc.perform(get("/api/v1/claims/c-any/usages"))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value(40101));
    }

    @Test
    @DisplayName("影响面：按事实族匹配跨版本引用，并标出哪条落在当前版本")
    void usagesMatchWholeFamily() throws Exception {
        // 一个事实族两个版本：v1 被 A 的旧版本引用，v2 被 B 的当前版本引用
        seedClaim(OWNER, "fam-e20c-1", "clm-e20c-1-v1");
        seedClaim(OWNER, "fam-e20c-1", "clm-e20c-1-v2");

        long[] appA = seedApplicationWithVersion(OWNER, "旧职位");
        attachRef(OWNER, appA[1], "clm-e20c-1-v1");
        // 追加 v2，使 A 的 v1 变成历史版本
        store.appendVersion(OWNER, appA[0], ApplicationVersionKind.RESUME,
                "A 二稿", ApplicationVersionCause.USER_EDIT, "manual");

        long[] appB = seedApplicationWithVersion(OWNER, "新职位");
        attachRef(OWNER, appB[1], "clm-e20c-1-v2");

        // 从 v2 的 claimId 查询，仍必须覆盖引用 v1 的那条（族匹配，不是字符串相等）
        mockMvc.perform(get("/api/v1/claims/clm-e20c-1-v2/usages")
                        .header("Authorization", bearer(OWNER)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.claimFamilyId").value("fam-e20c-1"))
                .andExpect(jsonPath("$.data.totalUsages").value(2))
                .andExpect(jsonPath("$.data.applicationCount").value(2))
                .andExpect(jsonPath("$.data.versionCount").value(2))
                .andExpect(jsonPath("$.data.currentVersionUsages").value(1))
                .andExpect(jsonPath("$.data.unreadableRefCount").value(0))
                .andExpect(jsonPath("$.data.usages[0].applicationId").value(appA[0]))
                .andExpect(jsonPath("$.data.usages[0].versionNo").value(1))
                .andExpect(jsonPath("$.data.usages[0].currentVersion").value(false))
                .andExpect(jsonPath("$.data.usages[1].applicationId").value(appB[0]))
                .andExpect(jsonPath("$.data.usages[1].currentVersion").value(true))
                .andExpect(jsonPath("$.data.usages[1].jobTitle").value("新职位"));
    }

    @Test
    @DisplayName("影响面：未被引用时返回空列表并说明（不伪造已被使用）")
    void usagesEmptyWhenNeverCited() throws Exception {
        seedClaim(OWNER, "fam-e20c-2", "clm-e20c-2-v1");
        seedApplicationWithVersion(OWNER, "无关职位");

        mockMvc.perform(get("/api/v1/claims/clm-e20c-2-v1/usages")
                        .header("Authorization", bearer(OWNER)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.totalUsages").value(0))
                .andExpect(jsonPath("$.data.applicationCount").value(0))
                .andExpect(jsonPath("$.data.usages").isEmpty())
                .andExpect(jsonPath("$.data.note").isNotEmpty());
    }

    @Test
    @DisplayName("影响面：引用目标已不可读时单独计数，不猜测归属")
    void usagesCountsUnreadableRefs() throws Exception {
        seedClaim(OWNER, "fam-e20c-3", "clm-e20c-3-v1");
        long[] seeded = seedApplicationWithVersion(OWNER, "某职位");
        // 引用一个不存在（等价于已删除）的事实版本
        attachRef(OWNER, seeded[1], "clm-e20c-3-deleted");

        mockMvc.perform(get("/api/v1/claims/clm-e20c-3-v1/usages")
                        .header("Authorization", bearer(OWNER)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.totalUsages").value(0))
                .andExpect(jsonPath("$.data.unreadableRefCount").value(1))
                .andExpect(jsonPath("$.data.note").isNotEmpty());
    }

    @Test
    @DisplayName("影响面：跨用户 404 40407（不泄露该事实是否存在）")
    void usagesCrossUserRejected() throws Exception {
        seedClaim(OWNER, "fam-e20c-4", "clm-e20c-4-v1");

        mockMvc.perform(get("/api/v1/claims/clm-e20c-4-v1/usages")
                        .header("Authorization", bearer(OTHER)))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value(40407));
    }

    @Test
    @DisplayName("影响面：事实不存在 404 40407")
    void usagesUnknownClaimRejected() throws Exception {
        mockMvc.perform(get("/api/v1/claims/clm-not-exist/usages")
                        .header("Authorization", bearer(OWNER)))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value(40407));
    }

    // ------------------------------------------------------------------
    // E.20-D：影响面中的审批状态（真实审批记录，不靠版本新旧推断）
    // ------------------------------------------------------------------

    /** 给某材料版本种一条审批记录（id=0 由仓储分配序号）。 */
    private void seedApproval(long userId, long applicationId, long versionId,
                              int versionNo, String contentHash, ApprovalStatus status) {
        approvals.insert(new Approval(0, userId, applicationId, versionId,
                ApplicationVersionKind.RESUME, contentHash, versionNo, status,
                Instant.parse("2026-12-03T00:00:00Z"), userId, null, null,
                Instant.parse("2026-12-03T00:00:00Z")));
    }

    @Test
    @DisplayName("影响面：已批准材料版本标注 approved，并计入已批准引用数")
    void usagesShowApprovedStatus() throws Exception {
        seedClaim(OWNER, "fam-e20d-1", "clm-e20d-1-v1");
        long[] seeded = seedApplicationWithVersion(OWNER, "已批准职位");
        attachRef(OWNER, seeded[1], "clm-e20d-1-v1");
        seedApproval(OWNER, seeded[0], seeded[1], 1,
                ClaimIds.sha256Hex("已批准正文"), ApprovalStatus.APPROVED);

        mockMvc.perform(get("/api/v1/claims/clm-e20d-1-v1/usages")
                        .header("Authorization", bearer(OWNER)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.approvedUsages").value(1))
                .andExpect(jsonPath("$.data.historicalUsages").value(0))
                .andExpect(jsonPath("$.data.usages[0].approvalStatus").value("approved"))
                .andExpect(jsonPath("$.data.usages[0].approvalExpired").value(false))
                .andExpect(jsonPath("$.data.usages[0].currentVersion").value(true))
                .andExpect(jsonPath("$.data.note").isNotEmpty());
    }

    @Test
    @DisplayName("影响面：未审批版本 approvalStatus 为空，不伪装成已批准")
    void usagesShowNullApprovalWhenNeverApproved() throws Exception {
        seedClaim(OWNER, "fam-e20d-2", "clm-e20d-2-v1");
        long[] seeded = seedApplicationWithVersion(OWNER, "未审批职位");
        attachRef(OWNER, seeded[1], "clm-e20d-2-v1");

        mockMvc.perform(get("/api/v1/claims/clm-e20d-2-v1/usages")
                        .header("Authorization", bearer(OWNER)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.approvedUsages").value(0))
                .andExpect(jsonPath("$.data.usages[0].approvalStatus").doesNotExist());
    }

    @Test
    @DisplayName("影响面：已消费审批不算\"已批准\"（两个概念不混用）")
    void usagesConsumedApprovalIsNotApproved() throws Exception {
        seedClaim(OWNER, "fam-e20d-3", "clm-e20d-3-v1");
        long[] seeded = seedApplicationWithVersion(OWNER, "已消费职位");
        attachRef(OWNER, seeded[1], "clm-e20d-3-v1");
        seedApproval(OWNER, seeded[0], seeded[1], 1,
                ClaimIds.sha256Hex("已消费正文"), ApprovalStatus.CONSUMED);

        mockMvc.perform(get("/api/v1/claims/clm-e20d-3-v1/usages")
                        .header("Authorization", bearer(OWNER)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.approvedUsages").value(0))
                .andExpect(jsonPath("$.data.usages[0].approvalStatus").value("consumed"));
    }

    @Test
    @DisplayName("影响面：历史版本引用单独计数，当前/历史不混淆")
    void usagesMarkHistoricalVersions() throws Exception {
        seedClaim(OWNER, "fam-e20d-4", "clm-e20d-4-v1");
        long[] seeded = seedApplicationWithVersion(OWNER, "历史版本职位");
        attachRef(OWNER, seeded[1], "clm-e20d-4-v1");
        // 追加 v2 → v1 成为历史版本
        store.appendVersion(OWNER, seeded[0], ApplicationVersionKind.RESUME,
                "v2 正文", ApplicationVersionCause.USER_EDIT, "manual");

        mockMvc.perform(get("/api/v1/claims/clm-e20d-4-v1/usages")
                        .header("Authorization", bearer(OWNER)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.totalUsages").value(1))
                .andExpect(jsonPath("$.data.currentVersionUsages").value(0))
                .andExpect(jsonPath("$.data.historicalUsages").value(1))
                .andExpect(jsonPath("$.data.usages[0].currentVersion").value(false));
    }

    @Test
    @DisplayName("影响面：同一版本重复引用不产生重复版本计数")
    void usagesCountRepeatedRefsOnSameVersion() throws Exception {
        seedClaim(OWNER, "fam-e20d-5", "clm-e20d-5-v1");
        long[] seeded = seedApplicationWithVersion(OWNER, "重复引用职位");
        store.save(OWNER, seeded[1], List.of(
                new GenerationClaimRefRepository.NewRef(0, "clm-e20d-5-v1", null,
                        GenerationClaimRefRole.PRIMARY),
                new GenerationClaimRefRepository.NewRef(1, "clm-e20d-5-v1", null,
                        GenerationClaimRefRole.SUPPORTING)));

        mockMvc.perform(get("/api/v1/claims/clm-e20d-5-v1/usages")
                        .header("Authorization", bearer(OWNER)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.totalUsages").value(2))
                .andExpect(jsonPath("$.data.versionCount").value(1))
                .andExpect(jsonPath("$.data.applicationCount").value(1));
    }

    // ------------------------------------------------------------------
    // E.20-E：当前事实版本 / 旧事实版本引用的区分
    // ------------------------------------------------------------------

    @Test
    @DisplayName("事实影响面：区分引用当前事实版本与仍引用旧版本（材料侧也是当前版本）")
    void usagesSeparateCurrentAndStaleClaimVersions() throws Exception {
        // 同一族两个版本：v2 是当前版本
        long fam1v1 = seedClaimVersion(OWNER, "fam-e20e-1", "clm-e20e-1-v1", 1, null);
        seedClaimVersion(OWNER, "fam-e20e-1", "clm-e20e-1-v2", 2, fam1v1);

        long[] appA = seedApplicationWithVersion(OWNER, "旧引用职位");
        attachRef(OWNER, appA[1], "clm-e20e-1-v1");
        long[] appB = seedApplicationWithVersion(OWNER, "新引用职位");
        attachRef(OWNER, appB[1], "clm-e20e-1-v2");

        // 用旧版本 id 查询：分类仍以"族当前版本"为准，而不是以入参为准
        mockMvc.perform(get("/api/v1/claims/clm-e20e-1-v1/usages")
                        .header("Authorization", bearer(OWNER)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.familyCurrentVersionNo").value(2))
                .andExpect(jsonPath("$.data.familyCurrentClaimId").value("clm-e20e-1-v2"))
                .andExpect(jsonPath("$.data.totalUsages").value(2))
                .andExpect(jsonPath("$.data.currentClaimVersionUsages").value(1))
                .andExpect(jsonPath("$.data.staleClaimVersionUsages").value(1))
                .andExpect(jsonPath("$.data.usages[0].claimVersionNo").value(1))
                .andExpect(jsonPath("$.data.usages[0].referencesCurrentClaimVersion").value(false))
                .andExpect(jsonPath("$.data.usages[1].claimVersionNo").value(2))
                .andExpect(jsonPath("$.data.usages[1].referencesCurrentClaimVersion").value(true))
                .andExpect(jsonPath("$.data.note").isNotEmpty());
    }

    @Test
    @DisplayName("事实影响面：多个旧版本被不同材料引用时都计入旧版本引用")
    void usagesCountMultipleStaleClaimVersions() throws Exception {
        long fam2v1 = seedClaimVersion(OWNER, "fam-e20e-2", "clm-e20e-2-v1", 1, null);
        long fam2v2 = seedClaimVersion(OWNER, "fam-e20e-2", "clm-e20e-2-v2", 2, fam2v1);
        seedClaimVersion(OWNER, "fam-e20e-2", "clm-e20e-2-v3", 3, fam2v2);

        long[] appA = seedApplicationWithVersion(OWNER, "职位甲");
        attachRef(OWNER, appA[1], "clm-e20e-2-v1");
        long[] appB = seedApplicationWithVersion(OWNER, "职位乙");
        attachRef(OWNER, appB[1], "clm-e20e-2-v2");

        mockMvc.perform(get("/api/v1/claims/clm-e20e-2-v3/usages")
                        .header("Authorization", bearer(OWNER)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.familyCurrentVersionNo").value(3))
                .andExpect(jsonPath("$.data.currentClaimVersionUsages").value(0))
                .andExpect(jsonPath("$.data.staleClaimVersionUsages").value(2))
                .andExpect(jsonPath("$.data.totalUsages").value(2));
    }

    @Test
    @DisplayName("事实影响面：同一条引用既可能\"材料当前版本\"又\"引用旧事实版本\"，两个维度不混用")
    void usagesMaterialCurrentButClaimStale() throws Exception {
        long fam3v1 = seedClaimVersion(OWNER, "fam-e20e-3", "clm-e20e-3-v1", 1, null);
        seedClaimVersion(OWNER, "fam-e20e-3", "clm-e20e-3-v2", 2, fam3v1);

        long[] seeded = seedApplicationWithVersion(OWNER, "当前材料引用旧事实");
        attachRef(OWNER, seeded[1], "clm-e20e-3-v1");

        mockMvc.perform(get("/api/v1/claims/clm-e20e-3-v2/usages")
                        .header("Authorization", bearer(OWNER)))
                .andExpect(status().isOk())
                // 材料版本是当前版本
                .andExpect(jsonPath("$.data.usages[0].currentVersion").value(true))
                .andExpect(jsonPath("$.data.currentVersionUsages").value(1))
                // 但引用的是旧事实版本
                .andExpect(jsonPath("$.data.usages[0].referencesCurrentClaimVersion").value(false))
                .andExpect(jsonPath("$.data.staleClaimVersionUsages").value(1));
    }

    @Test
    @DisplayName("事实影响面：族当前版本未被任何材料引用时，仍如实返回当前版本号")
    void usagesFamilyCurrentNotCited() throws Exception {
        long fam4v1 = seedClaimVersion(OWNER, "fam-e20e-4", "clm-e20e-4-v1", 1, null);
        seedClaimVersion(OWNER, "fam-e20e-4", "clm-e20e-4-v2", 2, fam4v1);
        long[] seeded = seedApplicationWithVersion(OWNER, "只引用旧版本");
        attachRef(OWNER, seeded[1], "clm-e20e-4-v1");

        mockMvc.perform(get("/api/v1/claims/clm-e20e-4-v2/usages")
                        .header("Authorization", bearer(OWNER)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.familyCurrentVersionNo").value(2))
                .andExpect(jsonPath("$.data.totalUsages").value(1))
                .andExpect(jsonPath("$.data.currentClaimVersionUsages").value(0))
                .andExpect(jsonPath("$.data.staleClaimVersionUsages").value(1));
    }

    @TestConfiguration
    static class Fixture {

        @Bean
        public InMemoryApplicationRepository inMemoryApplicationRepository() {
            return new InMemoryApplicationRepository();
        }

        @Bean
        public InMemoryJobRepository inMemoryJobRepository() {
            return new InMemoryJobRepository();
        }

        @Bean
        public InMemoryClaimRepository inMemoryClaimRepository() {
            return new InMemoryClaimRepository();
        }

        @Bean
        public InMemoryClaimEvidenceRepository inMemoryClaimEvidenceRepository() {
            return new InMemoryClaimEvidenceRepository();
        }

        @Bean
        public InMemoryClaimAuditLog inMemoryClaimAuditLog() {
            return new InMemoryClaimAuditLog();
        }

        @Bean
        public ClaimFamilyIdentityRegistry claimFamilyIdentityRegistry() {
            return new ConfiguredClaimFamilyIdentityRegistry(List.of());
        }

        @Bean
        public ClaimService claimService(
                InMemoryClaimRepository claims,
                InMemoryClaimEvidenceRepository evidence,
                InMemoryClaimAuditLog auditLog,
                ClaimFamilyIdentityRegistry identityRegistry) {
            return new ClaimService(claims, evidence, auditLog, identityRegistry,
                    Clock.fixed(Instant.parse("2026-11-30T12:00:00Z"), ZoneOffset.UTC));
        }

        @Bean
        public ApplicationMaterialStore applicationMaterialStore() {
            return new ApplicationMaterialStore(
                    Clock.fixed(Instant.parse("2026-11-30T12:00:00Z"), ZoneOffset.UTC));
        }

        @Bean
        public InMemoryApprovalRepository inMemoryApprovalRepository() {
            return new InMemoryApprovalRepository();
        }

        @Bean
        public MaterialsOverviewService materialsOverviewService(
                ApplicationRepository applicationRepository,
                JobRepository jobRepository,
                ApplicationMaterialStore store,
                InMemoryApprovalRepository approvalRepository,
                ClaimService claimService) {
            return new MaterialsOverviewService(
                    applicationRepository, jobRepository, store, approvalRepository,
                    claimService,
                    Clock.fixed(Instant.parse("2026-11-30T12:00:00Z"), ZoneOffset.UTC));
        }

        @Bean
        public CurrentUserProvider currentUserProvider() {
            return new SecurityContextCurrentUserProvider(true);
        }

        @Bean
        public AuthProperties authProperties() {
            AuthProperties properties = new AuthProperties();
            properties.getJwt().setPrimaryKid(AuthTestFixtures.PRIMARY_KID);
            properties.getJwt().getKeys().put(
                    AuthTestFixtures.PRIMARY_KID, "ERERERERERERERERERERERERERERERERERERERERERE=");
            return properties;
        }

        @Bean
        public JwtKeyRegistry jwtKeyRegistry(AuthProperties properties) {
            return new JwtKeyRegistry(
                    properties.getJwt().getPrimaryKid(), properties.getJwt().getKeys());
        }

        @Bean
        public JwtCodec jwtCodec(JwtKeyRegistry registry, AuthProperties properties) {
            return new JwtCodec(registry,
                    properties.getJwt().getIssuer(), properties.getJwt().getAudience(),
                    Clock.systemUTC());
        }

        @Bean
        public org.springframework.boot.jackson.autoconfigure.JsonMapperBuilderCustomizer
                failOnUnknownProperties() {
            return builder -> builder.enable(
                    tools.jackson.databind.DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES);
        }
    }
}
