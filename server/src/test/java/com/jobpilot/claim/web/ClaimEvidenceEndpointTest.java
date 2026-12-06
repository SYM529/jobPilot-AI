package com.jobpilot.claim.web;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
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

import com.jobpilot.auth.AuthTestFixtures;
import com.jobpilot.auth.config.AuthProperties;
import com.jobpilot.auth.identity.SecurityContextCurrentUserProvider;
import com.jobpilot.auth.token.JwtCodec;
import com.jobpilot.auth.token.JwtKeyRegistry;
import com.jobpilot.claim.audit.InMemoryClaimAuditLog;
import com.jobpilot.claim.domain.ClaimLocator;
import com.jobpilot.claim.domain.ClaimType;
import com.jobpilot.claim.repository.InMemoryClaimEvidenceRepository;
import com.jobpilot.claim.repository.InMemoryClaimRepository;
import com.jobpilot.claim.service.ClaimBatchReviewService;
import com.jobpilot.claim.service.ClaimFamilyIdentityRegistry;
import com.jobpilot.claim.service.ClaimService;
import com.jobpilot.claim.service.ConfiguredClaimFamilyIdentityRegistry;
import com.jobpilot.claim.service.EvidenceLocationService;
import com.jobpilot.resume.domain.ResumeFileType;
import com.jobpilot.resume.domain.ResumeParseStatus;
import com.jobpilot.resume.domain.ResumeSource;
import com.jobpilot.resume.repository.InMemoryResumeRepository;
import com.jobpilot.resume.repository.InMemoryResumeVersionRepository;
import com.jobpilot.resume.repository.ResumeRepository;
import com.jobpilot.resume.repository.ResumeVersionRepository;
import com.jobpilot.user.service.CurrentUserProvider;

/**
 * 证据定位与批量审核 HTTP 测试（E.5-E）。
 *
 * <p>真实链路：Controller → 服务层 → 领域校验（测试替身仓储）；
 * 匿名 401 / 跨用户 404 / 部分成功反馈都是真实行为。
 */
@WebMvcTest(
        controllers = {ClaimEvidenceController.class},
        properties = {
                "app.auth.jwt.primary-kid=k1",
                "app.auth.jwt.keys.k1=ERERERERERERERERERERERERERERERERERERERERERE="
        })
@Import(ClaimEvidenceEndpointTest.Fixture.class)
class ClaimEvidenceEndpointTest {

    private static final long OWNER = 7L;

    private static final long OTHER = 8L;

    private static final String RESUME_TEXT = "专业技能：\n熟悉 Java\n";

    private static final String EXCERPT = "熟悉 Java";

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private JwtCodec jwtCodec;

    @Autowired
    private InMemoryClaimRepository claims;

    @Autowired
    private InMemoryClaimEvidenceRepository evidence;

    @Autowired
    private InMemoryResumeVersionRepository versions;

    @Autowired
    private InMemoryResumeRepository resumes;

    @Autowired
    private ClaimService claimService;

    @BeforeEach
    void setUp() {
        claims.clear();
        evidence.clear();
        versions.clear();
        resumes.clear();
    }

    private String bearer(long userId) {
        return "Bearer " + jwtCodec.issue(userId);
    }

    /** 建 简历→版本→AI 候选（带摘录证据），返回 evidenceId。 */
    private String seedExtractedClaim(long userId, String content, String excerpt, String title) {
        var resume = resumes.insert(new ResumeRepository.NewResume(
                userId, title, title + "-" + userId, ResumeFileType.DOCX,
                com.jobpilot.claim.domain.ClaimIds.sha256Hex(title + userId),
                ResumeParseStatus.SUCCEEDED));
        var version = versions.create(userId, resume.id(), 1, content, ResumeSource.PARSE);
        return claimService.submitExtractedCandidates(userId, List.of(
                        new ClaimService.ExtractedCandidate(
                                ClaimType.SKILL, excerpt, null, version.id(), excerpt,
                                new ClaimLocator(null, 1, content.indexOf(excerpt),
                                        content.indexOf(excerpt) + excerpt.length()))))
                .get(0).evidenceId();
    }

    // ------------------------------------------------------------------
    // 认证与隔离
    // ------------------------------------------------------------------

    @Test
    @DisplayName("匿名定位：401 40101")
    void anonymousLocationRejected() throws Exception {
        mockMvc.perform(get("/api/v1/claims/evidence/ev_x/location"))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value(40101));
    }

    @Test
    @DisplayName("跨用户定位：404 40407（不泄露是否存在）")
    void crossUserLocationIsNotFound() throws Exception {
        String evidenceId = seedExtractedClaim(OWNER, RESUME_TEXT, EXCERPT, "我的简历");
        mockMvc.perform(get("/api/v1/claims/evidence/" + evidenceId + "/location")
                        .header("Authorization", bearer(OTHER)))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value(40407));
    }

    // ------------------------------------------------------------------
    // 定位正常链路
    // ------------------------------------------------------------------

    @Test
    @DisplayName("摘录定位：locatable=true，版本/偏移/上下文来自真实保存的数据")
    void excerptLocationSucceeds() throws Exception {
        String evidenceId = seedExtractedClaim(OWNER, RESUME_TEXT, EXCERPT, "我的简历");

        mockMvc.perform(get("/api/v1/claims/evidence/" + evidenceId + "/location")
                        .header("Authorization", bearer(OWNER)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.locatable").value(true))
                .andExpect(jsonPath("$.data.evidenceText").value(EXCERPT))
                .andExpect(jsonPath("$.data.resumeTitle").value("我的简历"))
                .andExpect(jsonPath("$.data.versionNo").value(1))
                .andExpect(jsonPath("$.data.locator.charStart").value(RESUME_TEXT.indexOf(EXCERPT)))
                .andExpect(jsonPath("$.data.contentLength").value(RESUME_TEXT.length()));
    }

    @Test
    @DisplayName("用户陈述定位：无简历锚点，原因如实为 user_statement")
    void userStatementLocationHasNoResumeAnchor() throws Exception {
        String claimId = claimService.submitStatement(OWNER,
                        new ClaimService.SubmitStatement(ClaimType.SKILL, "掌握 Go 语言")).claimId();
        claimService.confirm(OWNER, claimId);
        String evidenceId = evidence.findByClaim(OWNER, claimId).get(0).evidenceId();

        mockMvc.perform(get("/api/v1/claims/evidence/" + evidenceId + "/location")
                        .header("Authorization", bearer(OWNER)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.evidenceType").value("user_statement"))
                .andExpect(jsonPath("$.data.locatable").value(false))
                .andExpect(jsonPath("$.data.failureReason").value("user_statement"))
                .andExpect(jsonPath("$.data.claimId").value(claimId))
                .andExpect(jsonPath("$.data.verificationStatus").value("verified"))
                .andExpect(result -> org.assertj.core.api.Assertions.assertThat(
                                result.getResponse().getContentAsString())
                        .contains("\"resumeVersionId\":null"));
    }

    // ------------------------------------------------------------------
    // 批量审核
    // ------------------------------------------------------------------

    @Test
    @DisplayName("批量确认：逐条成功并如实汇总；失败项保持原状态可重新处理")
    void batchConfirmSucceeds() throws Exception {
        String ev1 = seedExtractedClaim(OWNER, RESUME_TEXT, EXCERPT, "我的简历");
        String claim1 = evidence.findByEvidenceIdAndUserId(ev1, OWNER).orElseThrow().claimId();
        String claim2 = claimService.submitExtractedCandidates(OWNER, List.of(
                        new ClaimService.ExtractedCandidate(
                                ClaimType.SKILL, "熟悉 Java 与 Spring Boot", null,
                                versions.create(OWNER,
                                        resumes.insert(new ResumeRepository.NewResume(
                                                OWNER, "简历二", "简历二-" + OWNER,
                                                ResumeFileType.DOCX,
                                                com.jobpilot.claim.domain.ClaimIds.sha256Hex(
                                                        "r2" + OWNER),
                                                ResumeParseStatus.SUCCEEDED))
                                                .id(), 1, "工作经历：\n熟悉 Java 与 Spring Boot\n",
                                        ResumeSource.PARSE).id(),
                                "熟悉 Java 与 Spring Boot",
                                new ClaimLocator(null, 1, 6, 6 + "熟悉 Java 与 Spring Boot".length()))))
                .get(0).claimId();

        String body = "{\"action\":\"confirm\",\"claimIds\":[\"" + claim1 + "\",\"" + claim2
                + "\",\"ev_not_exist\"]}";
        // 第三条是不存在的证据 ID 当 claimId 用 → 40407 失败项；前两条成功
        mockMvc.perform(post("/api/v1/claims/batch-review")
                        .header("Authorization", bearer(OWNER))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.action").value("confirm"))
                .andExpect(jsonPath("$.data.requested").value(3))
                .andExpect(jsonPath("$.data.succeeded").value(2))
                .andExpect(jsonPath("$.data.failed").value(1))
                .andExpect(jsonPath("$.data.results[0].claimId").value(claim1))
                .andExpect(jsonPath("$.data.results[0].success").value(true))
                .andExpect(jsonPath("$.data.results[0].verificationStatus").value("verified"))
                .andExpect(jsonPath("$.data.results[2].success").value(false))
                .andExpect(jsonPath("$.data.results[2].errorCode").value(40407));
    }

    @Test
    @DisplayName("批量请求体非法：action/claimIds 非法 → 400")
    void invalidBatchBodyRejected() throws Exception {
        mockMvc.perform(post("/api/v1/claims/batch-review")
                        .header("Authorization", bearer(OWNER))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"action\":\"delete\",\"claimIds\":[\"c_x\"]}"))
                .andExpect(status().isBadRequest());

        mockMvc.perform(post("/api/v1/claims/batch-review")
                        .header("Authorization", bearer(OWNER))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"action\":\"confirm\",\"claimIds\":[]}"))
                .andExpect(status().isBadRequest());
    }

    // ------------------------------------------------------------------
    // 装配
    // ------------------------------------------------------------------

    @TestConfiguration
    static class Fixture {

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
        public InMemoryResumeRepository inMemoryResumeRepository() {
            return new InMemoryResumeRepository();
        }

        @Bean
        public InMemoryResumeVersionRepository inMemoryResumeVersionRepository() {
            return new InMemoryResumeVersionRepository();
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
        public EvidenceLocationService evidenceLocationService(
                InMemoryClaimEvidenceRepository evidence,
                ClaimService claimService,
                InMemoryResumeVersionRepository versions,
                InMemoryResumeRepository resumes) {
            return new EvidenceLocationService(evidence, claimService, versions, resumes);
        }

        @Bean
        public ClaimBatchReviewService claimBatchReviewService(ClaimService claimService) {
            return new ClaimBatchReviewService(claimService);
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
