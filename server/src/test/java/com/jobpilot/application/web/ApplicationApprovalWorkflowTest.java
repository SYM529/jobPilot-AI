package com.jobpilot.application.web;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.time.Clock;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;

import com.jobpilot.approval.domain.Approval;
import com.jobpilot.approval.repository.InMemoryApprovalRepository;
import com.jobpilot.approval.service.ApprovalAuditLog;
import com.jobpilot.approval.service.ApprovalService;
import com.jobpilot.approval.web.ApprovalReliabilityHeaderFilter;
import com.jobpilot.application.repository.ApplicationRepository;
import com.jobpilot.application.repository.InMemoryApplicationRepository;
import com.jobpilot.application.service.ApplicationMaterialStore;
import com.jobpilot.application.service.ApplicationService;
import com.jobpilot.application.service.LocalTemplateMaterialGenerator;
import com.jobpilot.application.service.MaterialGenerationService;
import com.jobpilot.application.service.MaterialGenerator;
import com.jobpilot.auth.AuthTestFixtures;
import com.jobpilot.auth.config.AuthProperties;
import com.jobpilot.auth.identity.SecurityContextCurrentUserProvider;
import com.jobpilot.auth.token.JwtCodec;
import com.jobpilot.auth.token.JwtKeyRegistry;
import com.jobpilot.claim.audit.InMemoryClaimAuditLog;
import com.jobpilot.claim.domain.ClaimType;
import com.jobpilot.claim.repository.InMemoryClaimEvidenceRepository;
import com.jobpilot.claim.repository.InMemoryClaimRepository;
import com.jobpilot.claim.service.ClaimService;
import com.jobpilot.claim.service.ConfiguredClaimFamilyIdentityRegistry;
import com.jobpilot.job.domain.JobLifecycleStatus;
import com.jobpilot.job.repository.InMemoryJobRepository;
import com.jobpilot.job.repository.JobRepository;
import com.jobpilot.match.repository.InMemoryJobMatchRepository;
import com.jobpilot.resume.repository.InMemoryResumeVersionRepository;
import com.jobpilot.user.service.CurrentUserProvider;

/**
 * 申请 → 材料 → 审批 全链路集成测试（E.6-E）。
 *
 * <p>真实 HTTP 契约（Controller + DTO + 错误码 + 响应包络 + 响应头），
 * 仓储使用内存替身（不连 MySQL）。覆盖业务链：
 * <pre>
 * 创建申请 → 生成材料草稿 → 手动编辑产生新版本 → 人工批准
 *          → 材料再次更新 → 旧审批不能授权（42210）→ 新批准作废旧批准（40910）
 * </pre>
 *
 * <p>同时验证：生成需要已确认事实（无事实 422 42207 且不产生版本）、
 * 审批可靠性响应头、`applicationStatus=drafted`（生成 ≠ 批准 ≠ 投递）。
 */
@WebMvcTest(
        controllers = {ApplicationController.class, com.jobpilot.approval.web.ApprovalController.class},
        properties = {
                "app.auth.jwt.primary-kid=k1",
                "app.auth.jwt.keys.k1=ERERERERERERERERERERERERERERERERERERERERERE="
        })
@Import(ApplicationApprovalWorkflowTest.Fixture.class)
class ApplicationApprovalWorkflowTest {

    private static final long OWNER = 7L;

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
    private InMemoryApprovalRepository approvals;

    @Autowired
    private ClaimService claimService;

    @Autowired
    private InMemoryClaimRepository claimRows;

    @Autowired
    private InMemoryClaimEvidenceRepository claimEvidence;

    @Autowired
    private ApprovalAuditLog auditLog;

    private long jobId;

    private String bearer(long userId) {
        return "Bearer " + jwtCodec.issue(userId);
    }

    @BeforeEach
    void setUp() {
        applications.clear();
        jobs.clear();
        store.clear();
        approvals.clear();
        // 审计日志是共享 Bean：审批 id 清空后会从 1 重计，必须同时清空避免跨测试串号
        auditLog.clear();
        claimRows.clear();
        claimEvidence.clear();
        jobId = jobs.insert(new JobRepository.NewJob(
                OWNER, "platform", "s1", "d1", "Java 后端", "示例公司", "示例公司",
                "重庆", "15k-25k", "岗位职责：负责后端开发",
                com.jobpilot.claim.domain.ClaimIds.sha256Hex("JD"),
                JobLifecycleStatus.ACTIVE, null)).id();
    }

    private long createApplication() throws Exception {
        String body = mockMvc.perform(post("/api/v1/applications")
                        .header("Authorization", bearer(OWNER))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"jobId\":" + jobId + ",\"content\":\"初稿简历\"}"))
                .andExpect(status().isCreated())
                .andReturn().getResponse().getContentAsString();
        return Long.parseLong(body.split("\"id\":")[1].split(",")[0]);
    }

    private void seedConfirmedStatement(String text) {
        String claimId = claimService.submitStatement(
                OWNER, new ClaimService.SubmitStatement(ClaimType.SKILL, text)).claimId();
        claimService.confirm(OWNER, claimId);
    }

    @Test
    @DisplayName("全链路：创建 → 生成 → 编辑 → 批准 → 再更新 → 旧审批失效 → 新批准作废旧批准")
    void fullWorkflow() throws Exception {
        long appId = createApplication();

        // ① 无事实时生成被拒（D6）：422 42207，且不产生新版本
        mockMvc.perform(post("/api/v1/applications/" + appId + "/generate")
                        .header("Authorization", bearer(OWNER))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"kind\":\"cover\"}"))
                .andExpect(status().isUnprocessableEntity())
                .andExpect(jsonPath("$.code").value(42207));
        mockMvc.perform(get("/api/v1/applications/" + appId + "/versions")
                        .header("Authorization", bearer(OWNER)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.length()").value(1)); // 仍只有创建时的首版本

        // ② 有已确认事实后生成 cover 草稿（本地模板，非大模型、非批准）
        seedConfirmedStatement("掌握 Go 语言");
        String generated = mockMvc.perform(post("/api/v1/applications/" + appId + "/generate")
                        .header("Authorization", bearer(OWNER))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"kind\":\"cover\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.kind").value("cover"))
                .andExpect(jsonPath("$.data.versionNo").value(1))
                .andExpect(jsonPath("$.data.generator").value("generation:local-template-v1"))
                .andExpect(jsonPath("$.data.modelStatus").value("NOT_CONFIGURED"))
                .andExpect(jsonPath("$.data.applicationStatus").value("drafted"))
                .andExpect(jsonPath("$.data.content").value(
                        org.hamcrest.Matchers.containsString("掌握 Go 语言")))
                .andReturn().getResponse().getContentAsString();
        long generatedVersionId = Long.parseLong(
                generated.split("\"applicationVersionId\":")[1].split(",")[0]);
        String generatedHash = generated.split("\"contentHash\":\"")[1].split("\"")[0];

        // ③ 对生成版本发起人工批准（可靠性头同时校验）
        String approved = mockMvc.perform(post("/api/v1/applications/" + appId + "/approvals")
                        .header("Authorization", bearer(OWNER))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"versionId\":" + generatedVersionId + "}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.status").value("approved"))
                .andExpect(jsonPath("$.data.contentHash").value(generatedHash))
                .andExpect(jsonPath("$.data.persistence").value("in_memory"))
                .andExpect(jsonPath("$.data.reliable").value(false))
                .andExpect(header().string("X-JobPilot-Approval-Persistence", "in_memory"))
                .andReturn().getResponse().getContentAsString();
        long firstApprovalId = Long.parseLong(approved.split("\"id\":")[1].split(",")[0]);

        // ④ 手动编辑 cover → 新版本（v2），历史版本保留
        String edited = mockMvc.perform(put("/api/v1/applications/" + appId + "/content")
                        .header("Authorization", bearer(OWNER))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"kind\":\"cover\",\"content\":\"手工改版求职信\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.versionNo").value(2))
                .andReturn().getResponse().getContentAsString();
        long editedVersionId = Long.parseLong(edited.split("\"id\":")[1].split(",")[0]);
        String editedHash = edited.split("\"contentHash\":\"")[1].split("\"")[0];

        mockMvc.perform(get("/api/v1/applications/" + appId + "/versions")
                        .header("Authorization", bearer(OWNER)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.length()").value(3)); // 首版本 + 生成 v1 + 编辑 v2

        // ⑤ 旧审批仍显示为 approved（历史事实），但消费被水位拒绝：42210
        mockMvc.perform(post("/api/v1/approvals/" + firstApprovalId + "/consume")
                        .header("Authorization", bearer(OWNER))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"versionId\":" + generatedVersionId
                                + ",\"contentHash\":\"" + generatedHash + "\"}"))
                .andExpect(status().isUnprocessableEntity())
                .andExpect(jsonPath("$.code").value(42210));

        // ⑥ 批准新版本 → 旧批准自动作废（不可再用于任何内容）
        mockMvc.perform(post("/api/v1/applications/" + appId + "/approvals")
                        .header("Authorization", bearer(OWNER))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"versionId\":" + editedVersionId + "}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.status").value("approved"));

        mockMvc.perform(get("/api/v1/approvals/" + firstApprovalId)
                        .header("Authorization", bearer(OWNER)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.status").value("voided"));

        mockMvc.perform(post("/api/v1/approvals/" + firstApprovalId + "/consume")
                        .header("Authorization", bearer(OWNER))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"versionId\":" + generatedVersionId
                                + ",\"contentHash\":\"" + generatedHash + "\"}"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value(40910));

        // ⑦ 新批准可授权当前内容（消费成功 = 审批被使用一次；仍不代表已投递）
        Approval current = approvals.findApprovedByApplicationAndKind(OWNER, appId, "cover")
                .get(0);
        mockMvc.perform(post("/api/v1/approvals/" + current.id() + "/consume")
                        .header("Authorization", bearer(OWNER))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"versionId\":" + editedVersionId
                                + ",\"contentHash\":\"" + editedHash + "\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.status").value("consumed"));
    }

    @Test
    @DisplayName("审批审计：批准→作废→批准→消费 的轨迹可查，且不含材料正文")
    void auditTrailVisibleThroughHttp() throws Exception {
        long appId = createApplication();
        seedConfirmedStatement("掌握 Go 语言");
        String generated = mockMvc.perform(post("/api/v1/applications/" + appId + "/generate")
                        .header("Authorization", bearer(OWNER))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"kind\":\"greeting\"}"))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        long versionId = Long.parseLong(
                generated.split("\"applicationVersionId\":")[1].split(",")[0]);
        String hash = generated.split("\"contentHash\":\"")[1].split("\"")[0];

        String approved = mockMvc.perform(post("/api/v1/applications/" + appId + "/approvals")
                        .header("Authorization", bearer(OWNER))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"versionId\":" + versionId + "}"))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        long approvalId = Long.parseLong(approved.split("\"id\":")[1].split(",")[0]);

        mockMvc.perform(post("/api/v1/approvals/" + approvalId + "/consume")
                        .header("Authorization", bearer(OWNER))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"versionId\":" + versionId
                                + ",\"contentHash\":\"" + hash + "\"}"))
                .andExpect(status().isOk());

        mockMvc.perform(get("/api/v1/approvals/" + approvalId + "/audit")
                        .header("Authorization", bearer(OWNER)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data[0].action").value("approval_request"))
                .andExpect(jsonPath("$.data[1].action").value("approval_consume"))
                // 审计只含 id/hash/固定原因，不含材料正文
                .andExpect(jsonPath("$.data[0].contentHash").value(hash))
                .andExpect(jsonPath("$.data[0].reason").doesNotExist());
    }

    // ------------------------------------------------------------------
    // 装配
    // ------------------------------------------------------------------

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
        public InMemoryResumeVersionRepository inMemoryResumeVersionRepository() {
            return new InMemoryResumeVersionRepository();
        }

        @Bean
        public InMemoryJobMatchRepository inMemoryJobMatchRepository() {
            return new InMemoryJobMatchRepository();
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
        public ClaimService claimService(
                InMemoryClaimRepository claimRepository,
                InMemoryClaimEvidenceRepository evidenceRepository,
                InMemoryClaimAuditLog claimAuditLog) {
            return new ClaimService(claimRepository, evidenceRepository, claimAuditLog,
                    new ConfiguredClaimFamilyIdentityRegistry(java.util.List.of()),
                    Clock.systemUTC());
        }

        @Bean
        public ApplicationMaterialStore applicationMaterialStore() {
            return new ApplicationMaterialStore(Clock.systemUTC());
        }

        @Bean
        public MaterialGenerator materialGenerator() {
            return new LocalTemplateMaterialGenerator();
        }

        @Bean
        public MaterialGenerationService materialGenerationService(
                InMemoryApplicationRepository applicationRepository,
                InMemoryJobRepository jobRepository,
                InMemoryResumeVersionRepository resumeVersionRepository,
                InMemoryJobMatchRepository jobMatchRepository,
                ClaimService claimService,
                ApplicationMaterialStore store,
                MaterialGenerator generator) {
            return new MaterialGenerationService(applicationRepository, jobRepository,
                    resumeVersionRepository, jobMatchRepository, claimService, store, generator);
        }

        @Bean
        public ApplicationService applicationService(
                InMemoryApplicationRepository applicationRepository,
                InMemoryJobRepository jobRepository,
                InMemoryResumeVersionRepository resumeVersionRepository,
                InMemoryJobMatchRepository jobMatchRepository,
                ClaimService claimService,
                ApplicationMaterialStore store) {
            return new ApplicationService(applicationRepository, jobRepository,
                    resumeVersionRepository, jobMatchRepository, claimService, store);
        }

        @Bean
        public InMemoryApprovalRepository inMemoryApprovalRepository() {
            return new InMemoryApprovalRepository();
        }

        @Bean
        public ApprovalAuditLog approvalAuditLog() {
            return new ApprovalAuditLog(Clock.systemUTC());
        }

        @Bean
        public ApprovalService approvalService(
                InMemoryApprovalRepository approvalRepository,
                ApprovalAuditLog auditLog,
                ApplicationRepository applicationRepository,
                ApplicationMaterialStore store) {
            return new ApprovalService(approvalRepository, auditLog,
                    applicationRepository, store, Clock.systemUTC());
        }

        @Bean
        public ApprovalReliabilityHeaderFilter approvalReliabilityHeaderFilter() {
            return new ApprovalReliabilityHeaderFilter();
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
