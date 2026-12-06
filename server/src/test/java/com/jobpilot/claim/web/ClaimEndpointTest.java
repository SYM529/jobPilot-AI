package com.jobpilot.claim.web;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.hasSize;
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

import com.jobpilot.auth.AuthTestFixtures;
import com.jobpilot.auth.identity.SecurityContextCurrentUserProvider;
import com.jobpilot.auth.token.JwtCodec;
import com.jobpilot.auth.token.JwtKeyRegistry;
import com.jobpilot.claim.config.ClaimProperties;
import com.jobpilot.claim.service.ClaimFamilyIdentityRegistry;
import com.jobpilot.claim.service.ClaimService;
import com.jobpilot.claim.service.ConfiguredClaimFamilyIdentityRegistry;
import com.jobpilot.claim.audit.InMemoryClaimAuditLog;
import com.jobpilot.claim.repository.InMemoryClaimEvidenceRepository;
import com.jobpilot.claim.repository.InMemoryClaimRepository;
import com.jobpilot.user.service.CurrentUserProvider;

/**
 * 事实层 HTTP 测试（E.4-D）。
 *
 * <p>真实链路：Controller → ClaimService → 领域校验（测试替身仓储）。
 * 身份由真实 {@code JwtCodec} 签发，过滤器经生产 {@code AuthWebConfiguration} 装配，
 * 因此"匿名 401 / 伪造 userId 400 / 越权 404"都是真实行为，不是假装。
 */
@WebMvcTest(
        controllers = {ClaimController.class},
        properties = {
                "app.auth.jwt.primary-kid=k1",
                "app.auth.jwt.keys.k1=ERERERERERERERERERERERERERERERERERERERERERE="
        })
@Import(ClaimEndpointTest.Fixture.class)
class ClaimEndpointTest {

    private static final long OWNER = 7L;

    private static final long OTHER = 8L;

    /** E.13：切片里被配置为"身份待定"的事实族。 */
    static final String PENDING_FAMILY = "cf_e13_pending";

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private JwtCodec jwtCodec;

    @Autowired
    private InMemoryClaimRepository claims;

    @Autowired
    private InMemoryClaimEvidenceRepository evidence;

    @BeforeEach
    void setUp() {
        // 每个用例独立：清空共享替身（它们在同一个切片上下文里）
        claims.clear();
        evidence.clear();
    }

    private String bearer(long userId) {
        return "Bearer " + jwtCodec.issue(userId);
    }

    private static String submitBody(String type, String text) {
        return "{\"claimType\":\"" + type + "\",\"claimText\":\"" + text + "\"}";
    }

    // ------------------------------------------------------------------
    // 认证与隔离
    // ------------------------------------------------------------------

    @Test
    @DisplayName("匿名访问：401 40101")
    void anonymousIsRejected() throws Exception {
        mockMvc.perform(get("/api/v1/claims"))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value(40101));
    }

    @Test
    @DisplayName("请求体携带 userId：400（身份不来自请求体）")
    void bodyWithUserIdIsRejected() throws Exception {
        mockMvc.perform(post("/api/v1/claims")
                        .header("Authorization", bearer(OWNER))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"claimType\":\"skill\",\"claimText\":\"熟悉 Java\",\"userId\":8}"))
                .andExpect(status().isBadRequest());
    }

    @Test
    @DisplayName("跨用户读取：404 40407（不泄露是否存在）")
    void crossUserDetailIsNotFound() throws Exception {
        String claimId = submit("skill", "熟悉 Java");
        mockMvc.perform(get("/api/v1/claims/" + claimId).header("Authorization", bearer(OTHER)))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value(40407));
    }

    // ------------------------------------------------------------------
    // 正常链路
    // ------------------------------------------------------------------

    @Test
    @DisplayName("提交 → 待确认且无证据；确认 → 已确认且生成一条用户陈述证据")
    void submitThenConfirm() throws Exception {
        String claimId = submit("experience", "6 年 Java 后端开发经验");

        mockMvc.perform(get("/api/v1/claims/" + claimId).header("Authorization", bearer(OWNER)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.claim.verificationStatus").value("needs_review"))
                .andExpect(jsonPath("$.data.evidence", hasSize(0)));

        mockMvc.perform(post("/api/v1/claims/" + claimId + "/confirmation")
                        .header("Authorization", bearer(OWNER)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.claim.verificationStatus").value("verified"))
                .andExpect(jsonPath("$.data.evidence", hasSize(1)))
                .andExpect(jsonPath("$.data.evidence[0].evidenceType").value("user_statement"))
                .andExpect(jsonPath("$.data.evidence[0].statementSource").value("review_queue"))
                .andExpect(jsonPath("$.data.evidence[0].evidenceText")
                        .value("6 年 Java 后端开发经验"));
    }

    @Test
    @DisplayName("重复确认：409 40906（不静默成功）")
    void confirmTwiceIsConflict() throws Exception {
        String claimId = submit("skill", "熟悉 Java");
        mockMvc.perform(post("/api/v1/claims/" + claimId + "/confirmation")
                        .header("Authorization", bearer(OWNER)))
                .andExpect(status().isOk());

        mockMvc.perform(post("/api/v1/claims/" + claimId + "/confirmation")
                        .header("Authorization", bearer(OWNER)))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value(40906));
    }

    @Test
    @DisplayName("拒绝：状态 rejected 且没有证据")
    void rejectKeepsNoEvidence() throws Exception {
        String claimId = submit("skill", "熟悉 Go");

        mockMvc.perform(post("/api/v1/claims/" + claimId + "/rejection")
                        .header("Authorization", bearer(OWNER)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.claim.verificationStatus").value("rejected"))
                .andExpect(jsonPath("$.data.evidence", hasSize(0)));
    }

    @Test
    @DisplayName("修改：返回新版本，版本链保留旧版本")
    void updateCreatesNewVersion() throws Exception {
        String claimId = submit("skill", "熟悉 Java");

        mockMvc.perform(put("/api/v1/claims/" + claimId + "/content")
                        .header("Authorization", bearer(OWNER))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"claimText\":\"熟悉 Java 与 Spring Boot\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.claim.versionNo").value(2))
                .andExpect(jsonPath("$.data.claim.verificationStatus").value("needs_review"))
                .andExpect(jsonPath("$.data.versions", hasSize(2)));
    }

    @Test
    @DisplayName("列表：分页包络 + 只返回本人")
    void listIsTenantScoped() throws Exception {
        submit("skill", "熟悉 Java");

        mockMvc.perform(get("/api/v1/claims?page=1&pageSize=10")
                        .header("Authorization", bearer(OWNER)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.total").value(1))
                .andExpect(jsonPath("$.data.items[0].claimType").value("skill"));

        mockMvc.perform(get("/api/v1/claims").header("Authorization", bearer(OTHER)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.total").value(0));
    }

    @Test
    @DisplayName("E.5-B：resumeVersionId 过滤——只返回锚定该版本的事实；非法值 40001")
    void listByResumeVersion() throws Exception {
        // 锚定在版本 11 的已确认事实（简历摘录证据）
        claims.seed(new com.jobpilot.claim.domain.Claim(1, OWNER, "cf_rv", "c_rv_v1", 1,
                com.jobpilot.claim.domain.ClaimType.SKILL, "熟悉 Java",
                com.jobpilot.claim.domain.ClaimIds.sha256Hex("熟悉 Java"),
                com.jobpilot.claim.domain.ClaimSourceType.RESUME_PARSED,
                com.jobpilot.claim.domain.ClaimVerificationStatus.VERIFIED,
                null, null, java.time.Instant.parse("2026-11-28T12:00:00Z"),
                java.time.Instant.parse("2026-11-28T12:00:00Z"), null));
        evidence.seed(new com.jobpilot.claim.domain.ClaimEvidence(1, OWNER, "c_rv_v1", "cf_rv",
                11L, "ev_rv", com.jobpilot.claim.domain.EvidenceType.RESUME_EXCERPT,
                "熟悉 Java", new com.jobpilot.claim.domain.ClaimLocator(1, 1, 0, 7),
                null, null, null, null, null, null, null,
                java.time.Instant.parse("2026-11-28T12:00:00Z"), null));

        mockMvc.perform(get("/api/v1/claims?resumeVersionId=11")
                        .header("Authorization", bearer(OWNER)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.total").value(1))
                .andExpect(jsonPath("$.data.items[0].claimId").value("c_rv_v1"));

        // 他人不可见
        mockMvc.perform(get("/api/v1/claims?resumeVersionId=11")
                        .header("Authorization", bearer(OTHER)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.total").value(0));

        // 无锚定该版本的事实
        mockMvc.perform(get("/api/v1/claims?resumeVersionId=99")
                        .header("Authorization", bearer(OWNER)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.total").value(0));

        // 非法值
        mockMvc.perform(get("/api/v1/claims?resumeVersionId=0")
                        .header("Authorization", bearer(OWNER)))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(40001));
    }

    @Test
    @DisplayName("非法 claimType：400 40001")
    void invalidTypeIs400() throws Exception {
        mockMvc.perform(post("/api/v1/claims")
                        .header("Authorization", bearer(OWNER))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(submitBody("hobby", "钓鱼")))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(40001));
    }

    @Test
    @DisplayName("空白内容：400 40001 + 字段明细")
    void blankTextIs400WithField() throws Exception {
        mockMvc.perform(post("/api/v1/claims")
                        .header("Authorization", bearer(OWNER))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(submitBody("skill", "   ")))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(40001))
                .andExpect(jsonPath("$.data.errors[0].field").value("claimText"));
    }

    // ------------------------------------------------------------------

    private String submit(String type, String text) throws Exception {
        String body = mockMvc.perform(post("/api/v1/claims")
                        .header("Authorization", bearer(OWNER))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(submitBody(type, text)))
                .andExpect(status().isCreated())
                .andReturn().getResponse().getContentAsString(java.nio.charset.StandardCharsets.UTF_8);
        return com.jayway.jsonpath.JsonPath.read(body, "$.data.claim.claimId");
    }

    // ------------------------------------------------------------------
    // E.13：身份状态标注与身份待定工作区
    // ------------------------------------------------------------------

    @Test
    @DisplayName("E13-1 列表：逐条标注身份状态（待定族 pending_identity，其余 confirmed）")
    void listCarriesIdentityStatus() throws Exception {
        String normalClaimId = submit("skill", "熟悉 Java");
        String pendingClaimId = seedPending(OWNER, 1, "工作年限待核实", null).claimId();

        String body = mockMvc.perform(get("/api/v1/claims").header("Authorization", bearer(OWNER)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.items", hasSize(2)))
                .andReturn().getResponse().getContentAsString(java.nio.charset.StandardCharsets.UTF_8);

        java.util.Map<String, java.util.Map<String, Object>> byId = itemsById(body);
        assertThat(byId.get(normalClaimId).get("identityStatus")).isEqualTo("confirmed");
        assertThat(byId.get(normalClaimId).get("pendingIdentity")).isEqualTo(false);
        assertThat(byId.get(pendingClaimId).get("identityStatus")).isEqualTo("pending_identity");
        assertThat(byId.get(pendingClaimId).get("pendingIdentity")).isEqualTo(true);
    }

    @Test
    @DisplayName("E13-5 身份待定工作区：只返回本人的待定族最新版本（不是全部事实）")
    void pendingIdentityWorkspaceListsOnlyOwnPendingFamilies() throws Exception {
        submit("skill", "熟悉 Java");
        com.jobpilot.claim.domain.Claim oldVersion =
                seedPending(OWNER, 1, "旧版待核实内容", null);
        String latestId = seedPending(OWNER, 2, "新版待核实内容", oldVersion.id()).claimId();
        seedPending(OTHER, 1, "他人的待核实事实", null);

        String body = mockMvc.perform(get("/api/v1/claims/pending-identity")
                        .header("Authorization", bearer(OWNER)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data", hasSize(1)))
                .andExpect(jsonPath("$.data[0].claimId").value(latestId))
                .andExpect(jsonPath("$.data[0].pendingIdentity").value(true))
                .andExpect(jsonPath("$.data[0].identityStatus").value("pending_identity"))
                .andReturn().getResponse().getContentAsString(java.nio.charset.StandardCharsets.UTF_8);

        // 工作区不是"分页列表"，字段应与列表项一致（同一 DTO），不额外伪造证据
        assertThat(body).contains("\"claimText\"").doesNotContain("他人的待核实事实");

        // 另一用户看到的是自己的那些（此处为空），不会看到 OWNER 的待定事实
        mockMvc.perform(get("/api/v1/claims/pending-identity")
                        .header("Authorization", bearer(OTHER)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data", hasSize(1)))
                .andExpect(jsonPath("$.data[0].claimText").value("他人的待核实事实"));
    }

    @Test
    @DisplayName("E13-5 身份待定工作区：未认证 401；路径不被 /{claimId} 抢走")
    void pendingIdentityWorkspaceRequiresAuthAndKeepsLiteralPath() throws Exception {
        mockMvc.perform(get("/api/v1/claims/pending-identity"))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value(40101));

        // 字面量路径返回数组（若被 /{claimId} 吃掉，会变成对象或 404）
        mockMvc.perform(get("/api/v1/claims/pending-identity")
                        .header("Authorization", bearer(OWNER)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data").isArray());
    }

    @Test
    @DisplayName("E13-4 身份待定事实不能在此确认（后端 42204，前端隐藏按钮不算边界）")
    void pendingIdentityClaimCannotBeConfirmed() throws Exception {
        String pendingClaimId = seedPending(OWNER, 1, "工作年限待核实", null).claimId();

        mockMvc.perform(post("/api/v1/claims/" + pendingClaimId + "/confirmation")
                        .header("Authorization", bearer(OWNER)))
                .andExpect(status().isUnprocessableEntity())
                .andExpect(jsonPath("$.code").value(42204));
    }

    /** 列表项按 claimId 建索引（避免 JSONPath 过滤器的写法差异影响断言）。 */
    @SuppressWarnings("unchecked")
    private static java.util.Map<String, java.util.Map<String, Object>> itemsById(String body) {
        List<java.util.Map<String, Object>> items =
                com.jayway.jsonpath.JsonPath.read(body, "$.data.items");
        java.util.Map<String, java.util.Map<String, Object>> byId = new java.util.LinkedHashMap<>();
        for (java.util.Map<String, Object> item : items) {
            byId.put((String) item.get("claimId"), item);
        }
        return byId;
    }

    /**
     * 种入一条待定族的事实（族名在切片里被配置为 pending_identity）。
     *
     * <p>非首版必须指向上一版（领域规则），所以由调用方传入 {@code supersedesId}——
     * 测试不绕过这条规则，也不伪造版本链。
     */
    private com.jobpilot.claim.domain.Claim seedPending(
            long userId, int versionNo, String text, Long supersedesId) {
        String claimId = PENDING_FAMILY + "_v" + versionNo + "_" + userId;
        return claims.seed(new com.jobpilot.claim.domain.Claim(
                1L, userId, PENDING_FAMILY, claimId, versionNo,
                com.jobpilot.claim.domain.ClaimType.SKILL, text,
                com.jobpilot.claim.domain.ClaimIds.sha256Hex(text),
                com.jobpilot.claim.domain.ClaimSourceType.RESUME_PARSED,
                com.jobpilot.claim.domain.ClaimVerificationStatus.NEEDS_REVIEW,
                null, supersedesId, Instant.parse("2026-11-27T12:00:00Z"),
                Instant.parse("2026-11-27T12:00:00Z"), null));
    }

    /** 切片装配：真实服务 + 替身仓储（不是 Mock 服务）。 */
    @TestConfiguration(proxyBeanMethods = false)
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

        /**
         * E.13：把 {@code cf_e13_pending} 配成身份待定族，用于验证"列表能区分待定"
         * 与"身份待定工作区只返回本人事实"。其余族仍是默认的已确认。
         */
        @Bean
        public ClaimFamilyIdentityRegistry claimFamilyIdentityRegistry() {
            return new ConfiguredClaimFamilyIdentityRegistry(List.of(PENDING_FAMILY));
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
        public CurrentUserProvider currentUserProvider() {
            return new SecurityContextCurrentUserProvider(true);
        }

        @Bean
        public com.jobpilot.auth.config.AuthProperties authProperties() {
            com.jobpilot.auth.config.AuthProperties properties =
                    new com.jobpilot.auth.config.AuthProperties();
            properties.getJwt().setPrimaryKid(AuthTestFixtures.PRIMARY_KID);
            properties.getJwt().getKeys().put(
                    AuthTestFixtures.PRIMARY_KID, "ERERERERERERERERERERERERERERERERERERERERERE=");
            return properties;
        }

        @Bean
        public JwtKeyRegistry jwtKeyRegistry(com.jobpilot.auth.config.AuthProperties properties) {
            return new JwtKeyRegistry(
                    properties.getJwt().getPrimaryKid(), properties.getJwt().getKeys());
        }

        @Bean
        public JwtCodec jwtCodec(
                JwtKeyRegistry registry, com.jobpilot.auth.config.AuthProperties properties) {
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
