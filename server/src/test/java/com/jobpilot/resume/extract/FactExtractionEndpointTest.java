package com.jobpilot.resume.extract;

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
import org.springframework.test.web.servlet.MockMvc;

import com.jobpilot.aitask.domain.AiTask;
import com.jobpilot.aitask.domain.AiTaskType;
import com.jobpilot.aitask.repository.InMemoryAiTaskRepository;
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
import com.jobpilot.resume.domain.ResumeSource;
import com.jobpilot.resume.repository.InMemoryResumeVersionRepository;
import com.jobpilot.user.service.CurrentUserProvider;

/**
 * 抽取端点 HTTP 测试（E.5-C）。
 *
 * <p>真实链路：Controller → 编排服务 → 校验层 → ClaimService（测试替身仓储）。
 * 抽取器为可编程替身（不发真实网络调用）；匿名 401 / 跨用户 404 / 重复提交 409 /
 * 重试上限 422 都是真实行为。
 */
@WebMvcTest(
        controllers = {FactExtractionController.class},
        properties = {
                "app.auth.jwt.primary-kid=k1",
                "app.auth.jwt.keys.k1=ERERERERERERERERERERERERERERERERERERERERERE="
        })
@Import(FactExtractionEndpointTest.Fixture.class)
class FactExtractionEndpointTest {

    private static final long OWNER = 7L;

    private static final long OTHER = 8L;

    private static final long RESUME_ID = 55L;

    private static final String RESUME_TEXT = "专业技能：\n熟悉 Java 与 Spring Boot\n";

    /** 模拟另一个进程写下的成功结果（重启后只剩 ai_tasks.result_json）。 */
    private static final String PERSISTED_RESULT = """
            {"extractionTaskId":"fet_persisted001","status":"SUCCEEDED","summary":{
              "extractorVersion":"rules-stub-1","modelStatus":"NOT_CONFIGURED","realModel":false,
              "inputTextLength":31,"candidateCount":2,"validCount":2,"createdCount":1,
              "duplicateSkippedCount":1,"batchDuplicateCount":0,
              "rejected":[{"category":"skill","factText":"未定位事实","evidenceText":null,
                "reason":"no_reliable_evidence"}],
              "created":[{"claimId":"c1","claimFamilyId":"cf1","claimType":"skill",
                "claimText":"熟悉 Java","verificationStatus":"needs_review","evidenceId":"e1",
                "evidenceText":"熟悉 Java",
                "locator":{"page":null,"paragraph":2,"charStart":6,"charEnd":13}}]}}
            """;

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private JwtCodec jwtCodec;

    @Autowired
    private InMemoryResumeVersionRepository versions;

    @Autowired
    private InMemoryClaimRepository claims;

    @Autowired
    private ExtractionTaskRegistry registry;

    @Autowired
    private InMemoryAiTaskRepository aiTasks;

    @Autowired
    private StubFactExtractor extractor;

    @BeforeEach
    void setUp() {
        versions.clear();
        claims.clear();
        registry.clear();
        aiTasks.clear();
        extractor.next = StubFactExtractor.success();
    }

    private String bearer(long userId) {
        return "Bearer " + jwtCodec.issue(userId);
    }

    private long createVersion(long userId) {
        return versions.create(userId, RESUME_ID, 1, RESUME_TEXT, ResumeSource.PARSE).id();
    }

    // ------------------------------------------------------------------
    // 认证与隔离
    // ------------------------------------------------------------------

    @Test
    @DisplayName("匿名访问：401 40101")
    void anonymousIsRejected() throws Exception {
        mockMvc.perform(post("/api/v1/resumes/1/versions/1/fact-extraction"))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value(40101));
    }

    @Test
    @DisplayName("跨用户读取任务：404 40408（不泄露是否存在）")
    void crossUserTaskIsNotFound() throws Exception {
        long versionId = createVersion(OWNER);
        String body = mockMvc.perform(
                        post("/api/v1/resumes/" + RESUME_ID + "/versions/" + versionId + "/fact-extraction")
                                .header("Authorization", bearer(OWNER)))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        String taskId = com.jobpilot.resume.extract.FactExtractionEndpointTestSupport
                .extractTaskId(body);

        mockMvc.perform(get("/api/v1/fact-extraction-tasks/" + taskId)
                        .header("Authorization", bearer(OTHER)))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value(40408));
    }

    // ------------------------------------------------------------------
    // 正常链路
    // ------------------------------------------------------------------

    @Test
    @DisplayName("启动抽取 → SUCCEEDED；摘要含 NOT_CONFIGURED 与 needs_review 候选")
    void startExtractionSucceeds() throws Exception {
        long versionId = createVersion(OWNER);

        mockMvc.perform(
                        post("/api/v1/resumes/" + RESUME_ID + "/versions/" + versionId + "/fact-extraction")
                                .header("Authorization", bearer(OWNER)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.status").value("SUCCEEDED"))
                .andExpect(jsonPath("$.data.summary.modelStatus").value("NOT_CONFIGURED"))
                .andExpect(jsonPath("$.data.summary.realModel").value(false))
                .andExpect(jsonPath("$.data.summary.extractorVersion").value("rules-stub-1"))
                .andExpect(jsonPath("$.data.summary.inputTextLength").value(RESUME_TEXT.length()))
                .andExpect(jsonPath("$.data.summary.candidateCount").value(1))
                .andExpect(jsonPath("$.data.summary.validCount").value(1))
                .andExpect(jsonPath("$.data.summary.createdCount").value(1))
                .andExpect(jsonPath("$.data.summary.created[0].claimText").value("熟悉 Java 与 Spring Boot"))
                .andExpect(jsonPath("$.data.summary.created[0].verificationStatus").value("needs_review"))
                .andExpect(jsonPath("$.data.summary.created[0].locator.charStart").value(6))
                .andExpect(jsonPath("$.data.summary.rejected.length()").value(0));

        assertThatClaimCreated();
    }

    @Test
    @DisplayName("任务查询：latest 与 tasks 均可追溯")
    void taskQueriesWork() throws Exception {
        long versionId = createVersion(OWNER);
        mockMvc.perform(
                post("/api/v1/resumes/" + RESUME_ID + "/versions/" + versionId + "/fact-extraction")
                        .header("Authorization", bearer(OWNER))).andExpect(status().isOk());

        mockMvc.perform(get("/api/v1/resumes/" + RESUME_ID + "/versions/" + versionId
                        + "/fact-extraction/latest")
                        .header("Authorization", bearer(OWNER)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.status").value("SUCCEEDED"));

        mockMvc.perform(get("/api/v1/resumes/" + RESUME_ID + "/versions/" + versionId
                        + "/fact-extraction/tasks")
                        .header("Authorization", bearer(OWNER)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.length()").value(1));
    }

    @Test
    @DisplayName("重启后历史可回放：持久化任务可读、不可重试、跨用户不可见")
    void persistedHistoryIsRestored() throws Exception {
        long versionId = createVersion(OWNER);
        completeAiTask(OWNER, versionId, PERSISTED_RESULT);

        mockMvc.perform(get("/api/v1/resumes/" + RESUME_ID + "/versions/" + versionId
                        + "/fact-extraction/tasks")
                        .header("Authorization", bearer(OWNER)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.length()").value(1))
                .andExpect(jsonPath("$.data[0].taskId").value("fet_persisted001"))
                .andExpect(jsonPath("$.data[0].status").value("SUCCEEDED"))
                .andExpect(jsonPath("$.data[0].retryable").value(false))
                .andExpect(jsonPath("$.data[0].summary.createdCount").value(1))
                .andExpect(jsonPath("$.data[0].summary.created[0].claimText").value("熟悉 Java"))
                .andExpect(jsonPath("$.data[0].summary.created[0].locator.charStart").value(6))
                .andExpect(jsonPath("$.data[0].summary.rejected.length()").value(1));

        mockMvc.perform(get("/api/v1/resumes/" + RESUME_ID + "/versions/" + versionId
                        + "/fact-extraction/latest")
                        .header("Authorization", bearer(OWNER)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.taskId").value("fet_persisted001"));

        mockMvc.perform(get("/api/v1/fact-extraction-tasks/fet_persisted001")
                        .header("Authorization", bearer(OWNER)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.retryable").value(false));

        // 跨用户读不到他人的持久化历史
        mockMvc.perform(get("/api/v1/resumes/" + RESUME_ID + "/versions/" + versionId
                        + "/fact-extraction/latest")
                        .header("Authorization", bearer(OTHER)))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value(40408));
    }

    @Test
    @DisplayName("重启后质量统计包含持久化历史：不再归零")
    void statsIncludesPersistedHistory() throws Exception {
        long versionId = createVersion(OWNER);
        completeAiTask(OWNER, versionId, PERSISTED_RESULT);

        mockMvc.perform(get("/api/v1/fact-extraction-tasks/stats")
                        .header("Authorization", bearer(OWNER)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.taskCount").value(1))
                .andExpect(jsonPath("$.data.succeededCount").value(1))
                .andExpect(jsonPath("$.data.failedCount").value(0))
                .andExpect(jsonPath("$.data.byExtractor[0].extractorVersion").value("rules-stub-1"))
                .andExpect(jsonPath("$.data.byExtractor[0].candidateCount").value(2))
                .andExpect(jsonPath("$.data.byExtractor[0].validCount").value(2))
                .andExpect(jsonPath("$.data.byExtractor[0].rejectedCount").value(1))
                .andExpect(jsonPath("$.data.byExtractor[0].createdCount").value(1));
    }

    private void completeAiTask(long userId, long versionId, String resultJson) {
        String payload = "{\"resumeId\":" + RESUME_ID
                + ",\"resumeVersionId\":" + versionId + "}";
        AiTask queued = aiTasks.enqueue(
                userId, AiTaskType.FACT_EXTRACTION, "history-" + versionId, payload);
        Instant now = Instant.parse("2026-11-27T12:00:00Z");
        AiTask claimed = aiTasks.claimNext("test-worker", now, 60)
                .orElseThrow(() -> new IllegalStateException("没有可领取的任务"));
        org.assertj.core.api.Assertions.assertThat(claimed.id()).isEqualTo(queued.id());
        aiTasks.markCompleted(
                claimed.id(), "test-worker", claimed.leaseGeneration(), resultJson, now);
    }

    // ------------------------------------------------------------------
    // 防重复提交与失败重试
    // ------------------------------------------------------------------

    @Test
    @DisplayName("已有 RUNNING 任务：再次启动 → 409 40907（防重复抽取）")
    void duplicateSubmissionConflicts() throws Exception {
        long versionId = createVersion(OWNER);
        // 挂起一个 RUNNING 任务（模拟并发中的另一个请求）
        registry.createIfAbsent(OWNER, RESUME_ID, versionId);

        mockMvc.perform(
                        post("/api/v1/resumes/" + RESUME_ID + "/versions/" + versionId + "/fact-extraction")
                                .header("Authorization", bearer(OWNER)))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value(40907));
    }

    @Test
    @DisplayName("失败任务可重试；重试仍失败则计数增加")
    void failedTaskRetryIncrementsCounter() throws Exception {
        long versionId = createVersion(OWNER);
        extractor.next = StubFactExtractor.failure();
        String body = mockMvc.perform(
                        post("/api/v1/resumes/" + RESUME_ID + "/versions/" + versionId + "/fact-extraction")
                                .header("Authorization", bearer(OWNER)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.status").value("FAILED"))
                .andExpect(jsonPath("$.data.failureReason").value("ai_unavailable"))
                .andExpect(jsonPath("$.data.retryCount").value(0))
                .andReturn().getResponse().getContentAsString();
        String taskId = com.jobpilot.resume.extract.FactExtractionEndpointTestSupport
                .extractTaskId(body);

        // 重试仍失败：retryCount = 1（只统计失败重试）
        mockMvc.perform(post("/api/v1/fact-extraction-tasks/" + taskId + "/retry")
                        .header("Authorization", bearer(OWNER)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.status").value("FAILED"))
                .andExpect(jsonPath("$.data.retryCount").value(1));

        // 失败没有产生任何事实（无半成品）
        org.assertj.core.api.Assertions.assertThat(claims.size()).isZero();
    }

    @Test
    @DisplayName("重试次数耗尽：422 42205")
    void retryLimitEnforced() throws Exception {
        long versionId = createVersion(OWNER);
        extractor.next = StubFactExtractor.failure();
        String body = mockMvc.perform(
                        post("/api/v1/resumes/" + RESUME_ID + "/versions/" + versionId + "/fact-extraction")
                                .header("Authorization", bearer(OWNER)))
                .andReturn().getResponse().getContentAsString();
        String taskId = com.jobpilot.resume.extract.FactExtractionEndpointTestSupport
                .extractTaskId(body);

        extractor.next = StubFactExtractor.failure();
        for (int attempt = 0; attempt < FactExtractionTask.MAX_FAILED_RETRIES; attempt++) {
            mockMvc.perform(post("/api/v1/fact-extraction-tasks/" + taskId + "/retry")
                            .header("Authorization", bearer(OWNER)))
                    .andExpect(status().isOk());
        }
        mockMvc.perform(post("/api/v1/fact-extraction-tasks/" + taskId + "/retry")
                        .header("Authorization", bearer(OWNER)))
                .andExpect(status().isUnprocessableEntity())
                .andExpect(jsonPath("$.code").value(42205));
    }

    @Test
    @DisplayName("质量统计端点：透明计数来自真实任务，不冒充准确率")
    void statsEndpointAggregates() throws Exception {
        long versionId = createVersion(OWNER);
        mockMvc.perform(
                post("/api/v1/resumes/" + RESUME_ID + "/versions/" + versionId + "/fact-extraction")
                        .header("Authorization", bearer(OWNER))).andExpect(status().isOk());

        mockMvc.perform(get("/api/v1/fact-extraction-tasks/stats")
                        .header("Authorization", bearer(OWNER)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.taskCount").value(1))
                .andExpect(jsonPath("$.data.succeededCount").value(1))
                .andExpect(jsonPath("$.data.failedCount").value(0))
                .andExpect(jsonPath("$.data.byExtractor[0].extractorVersion").value("rules-stub-1"))
                .andExpect(jsonPath("$.data.byExtractor[0].candidateCount").value(1))
                .andExpect(jsonPath("$.data.byExtractor[0].createdCount").value(1));

        // 跨用户统计隔离
        mockMvc.perform(get("/api/v1/fact-extraction-tasks/stats")
                        .header("Authorization", bearer(OTHER)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.taskCount").value(0));
    }

    private void assertThatClaimCreated() {
        org.assertj.core.api.Assertions.assertThat(claims.size()).isEqualTo(1);
    }

    // ------------------------------------------------------------------
    // 装配
    // ------------------------------------------------------------------

    /** 可编程抽取器替身：按预设返回，不发真实网络调用。 */
    static class StubFactExtractor implements ResumeFactExtractor {

        static ExtractionOutcome success() {
            int start = RESUME_TEXT.indexOf("熟悉 Java 与 Spring Boot");
            String evidence = "熟悉 Java 与 Spring Boot";
            return new ExtractionOutcome(null, "rules-stub-1", "NOT_CONFIGURED", false,
                    List.of(new FactCandidate("skill", evidence, evidence,
                            // 证据在第 2 行 → 段落序号 2（1-based，E.9-R1）
                            start, start + evidence.length(), 2, null, null)));
        }

        static ExtractionOutcome failure() {
            return ExtractionOutcome.failure("ai_unavailable");
        }

        ExtractionOutcome next = success();

        @Override
        public ExtractionOutcome extract(long userId, String resumeText) {
            return next;
        }
    }

    @TestConfiguration
    static class Fixture {

        @Bean
        public InMemoryResumeVersionRepository inMemoryResumeVersionRepository() {
            return new InMemoryResumeVersionRepository();
        }

        @Bean
        public StubFactExtractor stubFactExtractor() {
            return new StubFactExtractor();
        }

        @Bean
        public ExtractionTaskRegistry extractionTaskRegistry() {
            return new ExtractionTaskRegistry(
                    Clock.fixed(Instant.parse("2026-11-27T12:00:00Z"), ZoneOffset.UTC));
        }

        @Bean
        public InMemoryAiTaskRepository aiTaskRepository() {
            return new InMemoryAiTaskRepository(
                    Clock.fixed(Instant.parse("2026-11-27T12:00:00Z"), ZoneOffset.UTC));
        }

        @Bean
        public ExtractionHistoryService extractionHistoryService(InMemoryAiTaskRepository aiTasks) {
            return new ExtractionHistoryService(aiTasks);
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
        public ResumeFactExtractionService resumeFactExtractionService(
                InMemoryResumeVersionRepository versions,
                StubFactExtractor extractor,
                ExtractionTaskRegistry registry,
                ClaimService claimService) {
            return new ResumeFactExtractionService(versions, extractor, registry, claimService);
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

/** 简单的 JSON 字段提取辅助（只取 taskId，避免在测试里引完整 JSON 库）。 */
final class FactExtractionEndpointTestSupport {

    private FactExtractionEndpointTestSupport() {
    }

    static String extractTaskId(String responseBody) {
        int index = responseBody.indexOf("\"taskId\":\"");
        if (index < 0) {
            throw new IllegalStateException("响应中没有 taskId：" + responseBody);
        }
        int start = index + "\"taskId\":\"".length();
        int end = responseBody.indexOf('"', start);
        return responseBody.substring(start, end);
    }
}
