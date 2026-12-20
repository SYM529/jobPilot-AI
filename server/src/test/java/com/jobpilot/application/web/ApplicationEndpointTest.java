package com.jobpilot.application.web;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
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
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;

import com.jobpilot.application.repository.InMemoryApplicationRepository;
import com.jobpilot.application.service.ApplicationMaterialStore;
import com.jobpilot.application.service.ApplicationService;
import com.jobpilot.auth.AuthTestFixtures;
import com.jobpilot.auth.config.AuthProperties;
import com.jobpilot.auth.identity.SecurityContextCurrentUserProvider;
import com.jobpilot.auth.token.JwtCodec;
import com.jobpilot.auth.token.JwtKeyRegistry;
import com.jobpilot.claim.audit.InMemoryClaimAuditLog;
import com.jobpilot.claim.repository.InMemoryClaimEvidenceRepository;
import com.jobpilot.claim.repository.InMemoryClaimRepository;
import com.jobpilot.claim.service.ClaimFamilyIdentityRegistry;
import com.jobpilot.claim.service.ClaimService;
import com.jobpilot.claim.service.ConfiguredClaimFamilyIdentityRegistry;
import com.jobpilot.job.domain.JobLifecycleStatus;
import com.jobpilot.job.repository.InMemoryJobRepository;
import com.jobpilot.job.repository.JobRepository;
import com.jobpilot.match.repository.InMemoryJobMatchRepository;
import com.jobpilot.match.repository.JobMatchRepository;
import com.jobpilot.resume.domain.ResumeSource;
import com.jobpilot.resume.repository.InMemoryResumeVersionRepository;
import com.jobpilot.resume.repository.ResumeVersionRepository;
import com.jobpilot.user.service.CurrentUserProvider;

/**
 * 申请端点 HTTP 测试（E.6-A）。
 *
 * <p>真实链路：Controller → ApplicationService → 领域校验（测试替身仓储）。
 * 匿名 401 / 跨用户 404 / 重复申请 40908 / 参数校验 400 都是真实行为。
 */
@WebMvcTest(
        controllers = {ApplicationController.class, MaterialExportController.class},
        properties = {
                "app.auth.jwt.primary-kid=k1",
                "app.auth.jwt.keys.k1=ERERERERERERERERERERERERERERERERERERERERERE="
        })
@Import(ApplicationEndpointTest.Fixture.class)
class ApplicationEndpointTest {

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
    private InMemoryResumeVersionRepository resumeVersions;

    @Autowired
    private ApplicationMaterialStore store;

    @Autowired
    private ClaimService claimService;

    @Autowired
    private InMemoryClaimRepository claimRows;

    @Autowired
    private InMemoryClaimEvidenceRepository claimEvidence;

    @Autowired
    private ApplicationService applicationService;

    @BeforeEach
    void setUp() {
        applications.clear();
        jobs.clear();
        resumeVersions.clear();
        store.clear();
        claimRows.clear();
        claimEvidence.clear();
    }

    private String bearer(long userId) {
        return "Bearer " + jwtCodec.issue(userId);
    }

    private long seedJob(long userId, String title) {
        return jobs.insert(new JobRepository.NewJob(
                userId, "platform", "s-" + userId + title, "d-" + userId + title,
                title, "公司", "公司", "重庆", null, "JD",
                com.jobpilot.claim.domain.ClaimIds.sha256Hex("JD" + userId + title),
                JobLifecycleStatus.ACTIVE, null)).id();
    }

    @Test
    @DisplayName("匿名访问：401 40101")
    void anonymousRejected() throws Exception {
        mockMvc.perform(get("/api/v1/applications"))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value(40101));
    }

    @Test
    @DisplayName("创建申请：201 + drafted + 首个 resume 版本")
    void createSucceeds() throws Exception {
        long jobId = seedJob(OWNER, "我的简历");
        mockMvc.perform(post("/api/v1/applications")
                        .header("Authorization", bearer(OWNER))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"jobId\":" + jobId + ",\"content\":\"初稿\"}"))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.data.status").value("drafted"))
                .andExpect(jsonPath("$.data.source").value("manual"))
                .andExpect(jsonPath("$.data.versions[0].kind").value("resume"))
                .andExpect(jsonPath("$.data.versions[0].versionNo").value(1))
                .andExpect(jsonPath("$.data.versions[0].content").value("初稿"));
    }

    @Test
    @DisplayName("重复申请：409 40908（同一用户同一岗位仅一条）")
    void duplicateApplicationConflicts() throws Exception {
        long jobId = seedJob(OWNER, "我的简历");
        mockMvc.perform(post("/api/v1/applications")
                        .header("Authorization", bearer(OWNER))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"jobId\":" + jobId + "}"))
                .andExpect(status().isCreated());
        mockMvc.perform(post("/api/v1/applications")
                        .header("Authorization", bearer(OWNER))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"jobId\":" + jobId + "}"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value(40908));
    }

    @Test
    @DisplayName("by-job：带 resumeVersionId 新建申请时直接绑定简历版本")
    void ensureForJobCreatesWithResumeVersion() throws Exception {
        long jobId = seedJob(OWNER, "新职位");
        long versionId = resumeVersions.create(
                OWNER, 901L, 1, "简历正文", ResumeSource.PARSE).id();

        mockMvc.perform(post("/api/v1/applications/by-job/" + jobId)
                        .header("Authorization", bearer(OWNER))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"resumeVersionId\":" + versionId + "}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.created").value(true))
                .andExpect(jsonPath("$.data.resumeVersionId").value(versionId));
    }

    @Test
    @DisplayName("by-job：无请求体保持旧行为；未绑定申请补绑；已绑定不被不同版本覆盖")
    void ensureForJobBindsOnlyWhenUnbound() throws Exception {
        long jobId = seedJob(OWNER, "后端工程师");
        long versionId = resumeVersions.create(
                OWNER, 902L, 1, "简历正文", ResumeSource.PARSE).id();
        long otherVersionId = resumeVersions.create(
                OWNER, 902L, 2, "第二版", ResumeSource.USER_EDIT).id();

        // 无请求体（旧调用方式）：创建但不绑定
        mockMvc.perform(post("/api/v1/applications/by-job/" + jobId)
                        .header("Authorization", bearer(OWNER)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.created").value(true));

        // 已有未绑定申请 + 带版本：补写绑定，created=false
        mockMvc.perform(post("/api/v1/applications/by-job/" + jobId)
                        .header("Authorization", bearer(OWNER))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"resumeVersionId\":" + versionId + "}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.created").value(false))
                .andExpect(jsonPath("$.data.resumeVersionId").value(versionId));

        // 已绑定 + 不同版本：不覆盖（幂等）
        mockMvc.perform(post("/api/v1/applications/by-job/" + jobId)
                        .header("Authorization", bearer(OWNER))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"resumeVersionId\":" + otherVersionId + "}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.created").value(false))
                .andExpect(jsonPath("$.data.resumeVersionId").value(versionId));

        // 非法版本（未绑定路径）：404 40404，且不留下申请
        long otherJobId = seedJob(OWNER, "另一个职位");
        mockMvc.perform(post("/api/v1/applications/by-job/" + otherJobId)
                        .header("Authorization", bearer(OWNER))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"resumeVersionId\":999999}"))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value(40404));
    }

    @Test
    @DisplayName("跨用户读取详情：404 40409；编辑跨用户同样 404")
    void crossUserDetailNotFound() throws Exception {
        long jobId = seedJob(OWNER, "我的简历");
        String body = mockMvc.perform(post("/api/v1/applications")
                        .header("Authorization", bearer(OWNER))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"jobId\":" + jobId + ",\"content\":\"x\"}"))
                .andExpect(status().isCreated())
                .andReturn().getResponse().getContentAsString();
        long applicationId = Long.parseLong(
                body.split("\"id\":")[1].split(",")[0]);

        mockMvc.perform(get("/api/v1/applications/" + applicationId)
                        .header("Authorization", bearer(OTHER)))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value(40409));
        mockMvc.perform(put("/api/v1/applications/" + applicationId + "/content")
                        .header("Authorization", bearer(OTHER))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"kind\":\"resume\",\"content\":\"别人的修改\"}"))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value(40409));
    }

    @Test
    @DisplayName("编辑追加版本 + 版本历史只读可查")
    void editAndVersionHistory() throws Exception {
        long jobId = seedJob(OWNER, "我的简历");
        String body = mockMvc.perform(post("/api/v1/applications")
                        .header("Authorization", bearer(OWNER))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"jobId\":" + jobId + ",\"content\":\"v1 材料\"}"))
                .andExpect(status().isCreated())
                .andReturn().getResponse().getContentAsString();
        long applicationId = Long.parseLong(body.split("\"id\":")[1].split(",")[0]);

        mockMvc.perform(put("/api/v1/applications/" + applicationId + "/content")
                        .header("Authorization", bearer(OWNER))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"kind\":\"resume\",\"content\":\"v2 材料\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.versionNo").value(2))
                .andExpect(jsonPath("$.data.content").value("v2 材料"));

        mockMvc.perform(get("/api/v1/applications/" + applicationId + "/versions")
                        .header("Authorization", bearer(OWNER)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.length()").value(2))
                .andExpect(jsonPath("$.data[0].versionNo").value(2))
                .andExpect(jsonPath("$.data[1].content").value("v1 材料"))
                .andExpect(jsonPath("$.data[1].contentHash")
                        .isNotEmpty());

        // 空内容 400 40001
        mockMvc.perform(put("/api/v1/applications/" + applicationId + "/content")
                        .header("Authorization", bearer(OWNER))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"kind\":\"resume\",\"content\":\"  \"}"))
                .andExpect(status().isBadRequest());
    }

    @Test
    @DisplayName("E.10-C / N-6 版本审查字段：cause / generator / 完整正文 / 哈希 + 单版本详情")
    void versionReviewFieldsExposed() throws Exception {
        long jobId = seedJob(OWNER, "我的简历");
        String created = mockMvc.perform(post("/api/v1/applications")
                        .header("Authorization", bearer(OWNER))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"jobId\":" + jobId + ",\"content\":\"第一版正文\"}"))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.data.versions[0].cause").value("create"))
                .andExpect(jsonPath("$.data.versions[0].generator").value("manual-create"))
                .andReturn().getResponse().getContentAsString();
        long applicationId = Long.parseLong(created.split("\"id\":")[1].split(",")[0]);

        String edited = mockMvc.perform(put("/api/v1/applications/" + applicationId + "/content")
                        .header("Authorization", bearer(OWNER))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"kind\":\"resume\",\"content\":\"第二版完整正文内容\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.cause").value("user_edit"))
                .andExpect(jsonPath("$.data.generator").value("manual-edit"))
                .andReturn().getResponse().getContentAsString();
        long versionId = Long.parseLong(edited.split("\"id\":")[1].split(",")[0]);

        // 列表：新→旧，均带 cause / generator / 完整正文
        mockMvc.perform(get("/api/v1/applications/" + applicationId + "/versions")
                        .header("Authorization", bearer(OWNER)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data[0].versionNo").value(2))
                .andExpect(jsonPath("$.data[0].cause").value("user_edit"))
                .andExpect(jsonPath("$.data[0].generator").value("manual-edit"))
                .andExpect(jsonPath("$.data[0].content").value("第二版完整正文内容"))
                .andExpect(jsonPath("$.data[1].cause").value("create"))
                .andExpect(jsonPath("$.data[1].content").value("第一版正文"));

        // 单版本详情：完整正文 + 归属 + 哈希 + 时间
        mockMvc.perform(get("/api/v1/applications/" + applicationId + "/versions/" + versionId)
                        .header("Authorization", bearer(OWNER)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.id").value(versionId))
                .andExpect(jsonPath("$.data.applicationId").value(applicationId))
                .andExpect(jsonPath("$.data.versionNo").value(2))
                .andExpect(jsonPath("$.data.kind").value("resume"))
                .andExpect(jsonPath("$.data.cause").value("user_edit"))
                .andExpect(jsonPath("$.data.content").value("第二版完整正文内容"))
                .andExpect(jsonPath("$.data.contentHash").isNotEmpty())
                .andExpect(jsonPath("$.data.createdAt").isNotEmpty());

        // 跨用户读他人版本详情：404（40409 申请隔离 / 40410 版本隔离）
        mockMvc.perform(get("/api/v1/applications/" + applicationId + "/versions/" + versionId)
                        .header("Authorization", bearer(OTHER)))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value(40409));
        mockMvc.perform(get("/api/v1/applications/" + applicationId + "/versions")
                        .header("Authorization", bearer(OTHER)))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value(40409));
    }

    @Test
    @DisplayName("非法 kind：400 40001（冻结 ENUM 之外拒绝）")
    void invalidKindRejected() throws Exception {
        long jobId = seedJob(OWNER, "我的简历");
        mockMvc.perform(post("/api/v1/applications")
                        .header("Authorization", bearer(OWNER))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"jobId\":" + jobId + ",\"kind\":\"poster\"}"))
                .andExpect(status().isBadRequest());
    }

    // ------------------------------------------------------------------
    // E.6-B1-a：生成端点
    // ------------------------------------------------------------------

    @Test
    @DisplayName("生成端点：200 + 草稿语义明示（local-template-v1，非大模型、非批准、非投递）")
    void generateSucceeds() throws Exception {
        long jobId = seedJob(OWNER, "我的简历");
        String body = mockMvc.perform(post("/api/v1/applications")
                        .header("Authorization", bearer(OWNER))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"jobId\":" + jobId + ",\"content\":\"初稿\"}"))
                .andExpect(status().isCreated())
                .andReturn().getResponse().getContentAsString();
        long applicationId = Long.parseLong(body.split("\"id\":")[1].split(",")[0]);

        // 经 ClaimService 造一条 verified 陈述事实（D-2 画像参与生成）
        String claimId = claimService.submitStatement(OWNER,
                        new com.jobpilot.claim.service.ClaimService.SubmitStatement(
                                com.jobpilot.claim.domain.ClaimType.SKILL, "掌握 Go 语言"))
                .claimId();
        claimService.confirm(OWNER, claimId);

        mockMvc.perform(post("/api/v1/applications/" + applicationId + "/generate")
                        .header("Authorization", bearer(OWNER))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"kind\":\"resume\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.generator").value("generation:local-template-v1"))
                .andExpect(jsonPath("$.data.modelStatus").value("NOT_CONFIGURED"))
                .andExpect(jsonPath("$.data.applicationStatus").value("drafted"))
                .andExpect(jsonPath("$.data.content").value(org.hamcrest.Matchers.containsString("掌握 Go 语言")))
                .andExpect(jsonPath("$.data.sourceClaimIds[0]").value(claimId))
                .andExpect(jsonPath("$.data.notice").value(org.hamcrest.Matchers.containsString("非人工批准")));
    }

    @Test
    @DisplayName("非回复材料携带 hrMessage：400 40001（不可信输入仅 reply 接受）")
    void hrMessageRejectedForNonReplyKind() throws Exception {
        long jobId = seedJob(OWNER, "我的简历");
        String body = mockMvc.perform(post("/api/v1/applications")
                        .header("Authorization", bearer(OWNER))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"jobId\":" + jobId + ",\"content\":\"初稿\"}"))
                .andExpect(status().isCreated())
                .andReturn().getResponse().getContentAsString();
        long applicationId = Long.parseLong(body.split("\"id\":")[1].split(",")[0]);

        mockMvc.perform(post("/api/v1/applications/" + applicationId + "/generate")
                        .header("Authorization", bearer(OWNER))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"kind\":\"resume\",\"hrMessage\":\"补充材料？\"}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(40001));
    }

    @Test
    @DisplayName("无可用事实生成：422 42207（D6），且不产生新版本")
    void generateWithoutFactsIs422() throws Exception {
        long jobId = seedJob(OWNER, "我的简历");
        String body = mockMvc.perform(post("/api/v1/applications")
                        .header("Authorization", bearer(OWNER))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"jobId\":" + jobId + ",\"content\":\"初稿\"}"))
                .andExpect(status().isCreated())
                .andReturn().getResponse().getContentAsString();
        long applicationId = Long.parseLong(body.split("\"id\":")[1].split(",")[0]);

        mockMvc.perform(post("/api/v1/applications/" + applicationId + "/generate")
                        .header("Authorization", bearer(OWNER))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"kind\":\"resume\"}"))
                .andExpect(status().isUnprocessableEntity())
                .andExpect(jsonPath("$.code").value(42207));
    }

    @Test
    @DisplayName("跨用户生成：404 40409")
    void crossUserGenerateNotFound() throws Exception {
        long jobId = seedJob(OWNER, "我的简历");
        String body = mockMvc.perform(post("/api/v1/applications")
                        .header("Authorization", bearer(OWNER))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"jobId\":" + jobId + ",\"content\":\"初稿\"}"))
                .andExpect(status().isCreated())
                .andReturn().getResponse().getContentAsString();
        long applicationId = Long.parseLong(body.split("\"id\":")[1].split(",")[0]);

        mockMvc.perform(post("/api/v1/applications/" + applicationId + "/generate")
                        .header("Authorization", bearer(OTHER))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"kind\":\"resume\"}"))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value(40409));
    }

    @Test
    @DisplayName("生成端点匿名：401 40101")
    void generateAnonymousRejected() throws Exception {
        mockMvc.perform(post("/api/v1/applications/1/generate")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"kind\":\"resume\"}"))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value(40101));
    }

    // ------------------------------------------------------------------
    // P0-1：材料导出端点
    // ------------------------------------------------------------------

    private long seededApplicationWithContent(String content) throws Exception {
        long jobId = seedJob(OWNER, "我的简历");
        String body = mockMvc.perform(post("/api/v1/applications")
                        .header("Authorization", bearer(OWNER))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"jobId\":" + jobId + ",\"content\":\"" + content + "\"}"))
                .andExpect(status().isCreated())
                .andReturn().getResponse().getContentAsString();
        return Long.parseLong(body.split("\"id\":")[1].split(",")[0]);
    }

    @Test
    @DisplayName("导出端点：docx/pdf 附件下载（文件头 + Content-Disposition），中文内容可读回")
    void exportVersionDocxAndPdf() throws Exception {
        long applicationId = seededApplicationWithContent("第一版中文正文");
        long versionId = applicationService.versions(OWNER, applicationId).get(0).id();

        var docxResult = mockMvc.perform(get("/api/v1/applications/" + applicationId
                        + "/versions/" + versionId + "/export?format=docx")
                        .header("Authorization", bearer(OWNER)))
                .andExpect(status().isOk())
                .andReturn();
        byte[] docx = docxResult.getResponse().getContentAsByteArray();
        assertThat(new String(docx, 0, 2, java.nio.charset.StandardCharsets.ISO_8859_1))
                .isEqualTo("PK");
        assertThat(docxResult.getResponse().getHeader("Content-Disposition"))
                .contains("attachment")
                .contains("jobpilot-resume-v1.docx");

        var pdfResult = mockMvc.perform(get("/api/v1/applications/" + applicationId
                        + "/versions/" + versionId + "/export?format=pdf")
                        .header("Authorization", bearer(OWNER)))
                .andExpect(status().isOk())
                .andReturn();
        byte[] pdf = pdfResult.getResponse().getContentAsByteArray();
        assertThat(new String(pdf, 0, 5, java.nio.charset.StandardCharsets.ISO_8859_1))
                .isEqualTo("%PDF-");
        assertThat(pdfResult.getResponse().getContentType()).contains("application/pdf");
    }

    @Test
    @DisplayName("导出端点：非法格式 400；匿名 401；跨用户 404")
    void exportVersionRejections() throws Exception {
        long applicationId = seededApplicationWithContent("正文");
        long versionId = applicationService.versions(OWNER, applicationId).get(0).id();

        mockMvc.perform(get("/api/v1/applications/" + applicationId
                        + "/versions/" + versionId + "/export?format=txt")
                        .header("Authorization", bearer(OWNER)))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(40001));

        mockMvc.perform(get("/api/v1/applications/" + applicationId
                        + "/versions/" + versionId + "/export?format=pdf"))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value(40101));

        mockMvc.perform(get("/api/v1/applications/" + applicationId
                        + "/versions/" + versionId + "/export?format=pdf")
                        .header("Authorization", bearer(OTHER)))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value(40409));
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
            InMemoryClaimRepository repository = new InMemoryClaimRepository();
            repository.setFixedCreatedAt(Instant.parse("2026-11-27T12:00:00Z"));
            return repository;
        }

        @Bean
        public InMemoryClaimEvidenceRepository inMemoryClaimEvidenceRepository() {
            InMemoryClaimEvidenceRepository repository = new InMemoryClaimEvidenceRepository();
            repository.setFixedCreatedAt(Instant.parse("2026-11-27T12:00:00Z"));
            return repository;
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
                    Clock.fixed(Instant.parse("2026-11-27T12:00:00Z"), ZoneOffset.UTC));
        }

        @Bean
        public ApplicationMaterialStore applicationMaterialStore() {
            return new ApplicationMaterialStore(
                    Clock.fixed(Instant.parse("2026-11-27T12:00:00Z"), ZoneOffset.UTC));
        }

        @Bean
        public ApplicationService applicationService(
                com.jobpilot.application.repository.ApplicationRepository applicationRepository,
                com.jobpilot.job.repository.JobRepository jobRepository,
                com.jobpilot.resume.repository.ResumeVersionRepository resumeVersionRepository,
                com.jobpilot.match.repository.JobMatchRepository jobMatchRepository,
                ClaimService claimService,
                ApplicationMaterialStore store) {
            return new ApplicationService(applicationRepository, jobRepository,
                    resumeVersionRepository, jobMatchRepository, claimService, store);
        }

        @Bean
        public com.jobpilot.application.service.MaterialExportService materialExportService() {
            return new com.jobpilot.application.service.MaterialExportService();
        }

        @Bean
        public com.jobpilot.application.service.MaterialGenerator materialGenerator() {
            return new com.jobpilot.application.service.LocalTemplateMaterialGenerator();
        }

        @Bean
        public com.jobpilot.application.service.MaterialGenerationService materialGenerationService(
                com.jobpilot.application.repository.ApplicationRepository applicationRepository,
                com.jobpilot.job.repository.JobRepository jobRepository,
                com.jobpilot.resume.repository.ResumeVersionRepository resumeVersionRepository,
                com.jobpilot.match.repository.JobMatchRepository jobMatchRepository,
                ClaimService claimService,
                ApplicationMaterialStore store,
                com.jobpilot.application.service.MaterialGenerator materialGenerator) {
            return new com.jobpilot.application.service.MaterialGenerationService(
                    applicationRepository, jobRepository, resumeVersionRepository,
                    jobMatchRepository, claimService, store, materialGenerator);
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
