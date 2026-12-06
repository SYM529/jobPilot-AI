package com.jobpilot.application.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.io.InputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.web.client.RestClient;

import com.jobpilot.application.domain.ApplicationVersion;
import com.jobpilot.application.domain.ApplicationStatus;
import com.jobpilot.application.domain.ApplicationVersionCause;
import com.jobpilot.application.domain.ApplicationVersionKind;
import com.jobpilot.application.repository.ApplicationRepository;
import com.jobpilot.application.repository.InMemoryApplicationRepository;
import com.jobpilot.claim.audit.InMemoryClaimAuditLog;
import com.jobpilot.claim.domain.ClaimLocator;
import com.jobpilot.claim.domain.ClaimType;
import com.jobpilot.claim.repository.InMemoryClaimEvidenceRepository;
import com.jobpilot.claim.repository.InMemoryClaimRepository;
import com.jobpilot.claim.service.ClaimService;
import com.jobpilot.claim.service.ConfiguredClaimFamilyIdentityRegistry;
import com.jobpilot.common.api.ApiErrorCode;
import com.jobpilot.common.exception.BusinessException;
import com.jobpilot.job.domain.JobLifecycleStatus;
import com.jobpilot.job.repository.InMemoryJobRepository;
import com.jobpilot.job.repository.JobRepository;
import com.jobpilot.match.parse.InternalCallSigner;
import com.jobpilot.match.repository.InMemoryJobMatchRepository;
import com.jobpilot.resume.config.AiServiceProperties;
import com.jobpilot.resume.domain.ResumeSource;
import com.jobpilot.resume.repository.InMemoryResumeVersionRepository;
import com.sun.net.httpserver.Headers;
import com.sun.net.httpserver.HttpServer;

/**
 * 内部 AI 结构化选择客户端测试（E.6-B1-c）。
 *
 * <p>用 JDK 内置 {@link HttpServer} 作桩（不引入新依赖），覆盖：
 * <ul>
 *   <li>正常契约（响应只有 Claim ID；请求只有 kind + slots，无事实文本）；</li>
 *   <li><b>HMAC 协议零改动</b>：用 {@link InternalCallSigner#sign} 重算签名对照，
 *       且 userId 头部来自入参（可信身份）；</li>
 *   <li>NOT_CONFIGURED（503/9003）准确映射，不映射成空选择/成功；</li>
 *   <li>503/9002（内部鉴权失败）→ 依赖不可用；连接失败 → 依赖不可用；</li>
 *   <li>响应违约（非法 JSON、多余 content 字段、空选择、200 里带 NOT_CONFIGURED）全部 fail-closed；</li>
 *   <li>端到端：AI 返回未知/重复 Claim ID → 服务层准入拒绝（50001），零新版本。</li>
 * </ul>
 */
class AiServiceMaterialSelectorTest {

    private static final long USER = 7L;

    private static final String SECRET = "e6b1c-spring-test-secret";

    private static final String PATH = "/api/v1/generation/materials";

    private static final Instant NOW = Instant.parse("2026-11-29T07:00:00Z");

    private static final String RESUME_TEXT = "专业技能：\n熟悉 Java\n";

    private HttpServer server;

    private AiServiceMaterialSelector selector;

    /** 桩：收到的请求体与头部（便于断言契约）。 */
    private final AtomicReference<String> capturedBody = new AtomicReference<>();

    private final AtomicReference<Headers> capturedHeaders = new AtomicReference<>();

    /** 桩：响应（状态码 + JSON）。 */
    private volatile int stubStatus = 200;

    private volatile String stubBody = "";

    private InMemoryApplicationRepository applications;

    private InMemoryJobRepository jobs;

    private InMemoryResumeVersionRepository resumeVersions;

    private InMemoryJobMatchRepository jobMatches;

    private ClaimService claimService;

    private ApplicationMaterialStore store;

    private long jobId;

    private long resumeVersionId;

    @BeforeEach
    void setUp() throws IOException {
        applications = new InMemoryApplicationRepository();
        jobs = new InMemoryJobRepository();
        resumeVersions = new InMemoryResumeVersionRepository();
        jobMatches = new InMemoryJobMatchRepository();
        claimService = new ClaimService(new InMemoryClaimRepository(),
                new InMemoryClaimEvidenceRepository(), new InMemoryClaimAuditLog(),
                new ConfiguredClaimFamilyIdentityRegistry(List.of()),
                Clock.fixed(NOW, ZoneOffset.UTC));
        store = new ApplicationMaterialStore(Clock.fixed(NOW, ZoneOffset.UTC));

        jobId = jobs.insert(new JobRepository.NewJob(
                USER, "platform", "s1", "d1", "Java 后端", "示例公司", "示例公司",
                "重庆", "15k-25k", "岗位职责：负责后端开发",
                com.jobpilot.claim.domain.ClaimIds.sha256Hex("JD"),
                JobLifecycleStatus.ACTIVE, null)).id();
        var resume = new com.jobpilot.resume.repository.InMemoryResumeRepository().insert(
                new com.jobpilot.resume.repository.ResumeRepository.NewResume(
                        USER, "我的简历", "k1", com.jobpilot.resume.domain.ResumeFileType.DOCX,
                        com.jobpilot.claim.domain.ClaimIds.sha256Hex("r"),
                        com.jobpilot.resume.domain.ResumeParseStatus.SUCCEEDED));
        resumeVersionId = resumeVersions.create(
                USER, resume.id(), 1, RESUME_TEXT, ResumeSource.PARSE).id();

        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext(PATH, exchange -> {
            byte[] request = readAll(exchange.getRequestBody());
            capturedBody.set(new String(request, StandardCharsets.UTF_8));
            capturedHeaders.set(exchange.getRequestHeaders());
            byte[] response = stubBody.getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "application/json");
            exchange.sendResponseHeaders(stubStatus, response.length);
            exchange.getResponseBody().write(response);
            exchange.close();
        });
        server.start();

        AiServiceProperties properties = new AiServiceProperties();
        properties.setBaseUrl("http://127.0.0.1:" + server.getAddress().getPort());
        properties.setInternalSecret(SECRET);
        SimpleClientHttpRequestFactory factory = new SimpleClientHttpRequestFactory();
        factory.setConnectTimeout(1500);
        factory.setReadTimeout(1500);
        RestClient restClient = RestClient.builder().requestFactory(factory).build();
        selector = new AiServiceMaterialSelector(
                properties, restClient, new InternalCallSigner(SECRET, Clock.fixed(NOW, ZoneOffset.UTC)));
    }

    @AfterEach
    void tearDown() {
        if (server != null) {
            server.stop(0);
        }
    }

    private static byte[] readAll(InputStream input) throws IOException {
        return input.readAllBytes();
    }

    private static List<MaterialGenerator.Slot> slots() {
        return List.of(
                new MaterialGenerator.Slot("c_fam1_v1", "skill"),
                new MaterialGenerator.Slot("c_fam2_v1", "experience"));
    }

    // ------------------------------------------------------------------
    // 正常契约 + HMAC 协议
    // ------------------------------------------------------------------

    @Test
    @DisplayName("正常响应：只解析 orderedClaimIds；请求只有 kind+slots；签名覆盖 userId 且协议未变")
    void successParsesOnlyClaimIdsAndSignsWithTrustedUserId() {
        stubStatus = 200;
        stubBody = "{\"generatorId\":\"ai-service-structured-v1\","
                + "\"modelStatus\":\"CONFIGURED\","
                + "\"orderedClaimIds\":[\"c_fam2_v1\",\"c_fam1_v1\"]}";

        MaterialGenerator.Selection selection =
                selector.selectFacts(USER, ApplicationVersionKind.RESUME, slots());

        assertThat(selection.orderedClaimIds()).containsExactly("c_fam2_v1", "c_fam1_v1");
        assertThat(selector.generatorId()).isEqualTo("ai-service-structured-v1");

        // 请求体：只有 kind + slots（claimId + category），无任何事实文本字段
        String body = capturedBody.get();
        assertThat(body).contains("\"kind\":\"resume\"");
        assertThat(body).contains("\"claimId\":\"c_fam1_v1\"");
        assertThat(body).contains("\"category\":\"skill\"");
        assertThat(body).doesNotContain("\"text\"");
        assertThat(body).doesNotContain("熟悉");

        // HMAC 协议零改动：按既有签名原文重算对照
        Headers headers = capturedHeaders.get();
        String timestamp = headers.getFirst("X-JobPilot-Timestamp");
        String nonce = headers.getFirst("X-JobPilot-Nonce");
        String userId = headers.getFirst("X-JobPilot-UserId");
        String signature = headers.getFirst("X-JobPilot-Signature");
        assertThat(userId).isEqualTo(Long.toString(USER));
        String expected = InternalCallSigner.sign(
                SECRET, "POST", PATH, timestamp, nonce,
                body.getBytes(StandardCharsets.UTF_8), userId);
        assertThat(signature).isEqualTo(expected);
    }

    // ------------------------------------------------------------------
    // NOT_CONFIGURED / 鉴权失败 / 连接失败 / 契约违约
    // ------------------------------------------------------------------

    @Test
    @DisplayName("503 + 9003（NOT_CONFIGURED）：准确映射 50302，不映射为空选择或成功")
    void modelNotConfiguredMapsToNotConfigured() {
        stubStatus = 503;
        stubBody = "{\"code\":9003,\"message\":\"NOT_CONFIGURED\",\"details\":[]}";

        assertThatThrownBy(() -> selector.selectFacts(USER, ApplicationVersionKind.RESUME, slots()))
                .isInstanceOf(BusinessException.class)
                .satisfies(ex -> assertThat(((BusinessException) ex).errorCode())
                        .isEqualTo(ApiErrorCode.GENERATION_MODEL_NOT_CONFIGURED));
    }

    @Test
    @DisplayName("503 + 9002（内部鉴权失败）：映射依赖不可用（配置问题，非 NOT_CONFIGURED）")
    void unauthorizedCallerMapsToDependencyUnavailable() {
        stubStatus = 503;
        stubBody = "{\"code\":9002,\"message\":\"内部调用签名无效\",\"details\":[]}";

        assertThatThrownBy(() -> selector.selectFacts(USER, ApplicationVersionKind.RESUME, slots()))
                .isInstanceOf(BusinessException.class)
                .satisfies(ex -> assertThat(((BusinessException) ex).errorCode())
                        .isEqualTo(ApiErrorCode.DEPENDENCY_UNAVAILABLE));
    }

    @Test
    @DisplayName("连接失败（服务未启动）：映射依赖不可用，不抛 NullPointer/静默成功")
    void connectionFailureMapsToDependencyUnavailable() {
        server.stop(0);
        server = null;

        assertThatThrownBy(() -> selector.selectFacts(USER, ApplicationVersionKind.RESUME, slots()))
                .isInstanceOf(BusinessException.class)
                .satisfies(ex -> assertThat(((BusinessException) ex).errorCode())
                        .isEqualTo(ApiErrorCode.DEPENDENCY_UNAVAILABLE));
    }

    @Test
    @DisplayName("响应非法 JSON：fail-closed（50001），不猜测内容")
    void invalidJsonRejected() {
        stubStatus = 200;
        stubBody = "not-a-json";

        assertThatThrownBy(() -> selector.selectFacts(USER, ApplicationVersionKind.RESUME, slots()))
                .isInstanceOf(BusinessException.class)
                .satisfies(ex -> assertThat(((BusinessException) ex).errorCode())
                        .isEqualTo(ApiErrorCode.INTERNAL_ERROR));
    }

    @Test
    @DisplayName("响应夹带 content 自由文本字段：严格反序列化拒绝（契约漂移 fail-closed）")
    void extraContentFieldRejected() {
        stubStatus = 200;
        stubBody = "{\"generatorId\":\"ai-service-structured-v1\","
                + "\"modelStatus\":\"CONFIGURED\","
                + "\"orderedClaimIds\":[\"c_fam1_v1\"],"
                + "\"content\":\"本人拥有 10 年经验\"}";

        assertThatThrownBy(() -> selector.selectFacts(USER, ApplicationVersionKind.RESUME, slots()))
                .isInstanceOf(BusinessException.class)
                .satisfies(ex -> assertThat(((BusinessException) ex).errorCode())
                        .isEqualTo(ApiErrorCode.INTERNAL_ERROR));
    }

    @Test
    @DisplayName("空选择：fail-closed（不允许空材料版本）")
    void emptySelectionRejected() {
        stubStatus = 200;
        stubBody = "{\"generatorId\":\"ai-service-structured-v1\","
                + "\"modelStatus\":\"CONFIGURED\",\"orderedClaimIds\":[]}";

        assertThatThrownBy(() -> selector.selectFacts(USER, ApplicationVersionKind.RESUME, slots()))
                .isInstanceOf(BusinessException.class)
                .satisfies(ex -> assertThat(((BusinessException) ex).errorCode())
                        .isEqualTo(ApiErrorCode.INTERNAL_ERROR));
    }

    @Test
    @DisplayName("200 但 modelStatus=NOT_CONFIGURED：双保险拒绝（不信任上游状态矛盾）")
    void notConfiguredInSuccessBodyRejected() {
        stubStatus = 200;
        stubBody = "{\"generatorId\":\"ai-service-structured-v1\","
                + "\"modelStatus\":\"NOT_CONFIGURED\","
                + "\"orderedClaimIds\":[\"c_fam1_v1\"]}";

        assertThatThrownBy(() -> selector.selectFacts(USER, ApplicationVersionKind.RESUME, slots()))
                .isInstanceOf(BusinessException.class)
                .satisfies(ex -> assertThat(((BusinessException) ex).errorCode())
                        .isEqualTo(ApiErrorCode.GENERATION_MODEL_NOT_CONFIGURED));
    }

    // ------------------------------------------------------------------
    // 端到端：AI 返回未知/重复 Claim ID → 服务层准入 fail-closed、零版本
    // ------------------------------------------------------------------

    private MaterialGenerationService serviceWithAiSelector() {
        return new MaterialGenerationService(
                applications, jobs, resumeVersions, jobMatches, claimService, store, selector);
    }

    private long seedApplication() {
        var app = applications.insert(new ApplicationRepository.NewApplication(
                USER, jobId, resumeVersionId, ApplicationStatus.DRAFTED,
                com.jobpilot.application.domain.ApplicationEnums.Source.MANUAL, null));
        store.appendVersion(USER, app.id(), ApplicationVersionKind.RESUME, "初稿", ApplicationVersionCause.CREATE, "manual-create");
        return app.id();
    }

    private String seedVerifiedClaim() {
        String claimId = claimService.submitExtractedCandidates(USER, List.of(
                        new ClaimService.ExtractedCandidate(
                                ClaimType.SKILL, "熟悉 Java", null, resumeVersionId, "熟悉 Java",
                                new ClaimLocator(null, 1, RESUME_TEXT.indexOf("熟悉 Java"),
                                        RESUME_TEXT.indexOf("熟悉 Java") + 7))))
                .get(0).claimId();
        claimService.confirm(USER, claimId);
        return claimId;
    }

    @Test
    @DisplayName("端到端：AI 返回未知 Claim ID → 服务层 50001，零新版本零引用")
    void unknownClaimFromAiIsFailClosedEndToEnd() {
        long appId = seedApplication();
        seedVerifiedClaim();
        stubStatus = 200;
        stubBody = "{\"generatorId\":\"ai-service-structured-v1\","
                + "\"modelStatus\":\"CONFIGURED\",\"orderedClaimIds\":[\"c_unknown_v1\"]}";

        assertThatThrownBy(() -> serviceWithAiSelector().generate(
                USER, appId, new MaterialGenerationService.GenerateCommand(
                        ApplicationVersionKind.RESUME, null)))
                .isInstanceOf(BusinessException.class)
                .satisfies(ex -> assertThat(((BusinessException) ex).errorCode())
                        .isEqualTo(ApiErrorCode.INTERNAL_ERROR));

        assertThat(store.findVersions(USER, appId)).hasSize(1);
        assertThat(store.findRefs(USER, store.findVersions(USER, appId).get(0).id())).isEmpty();
    }

    @Test
    @DisplayName("端到端：AI 返回重复 Claim ID → 服务层 50001，零新版本")
    void duplicateClaimFromAiIsFailClosedEndToEnd() {
        long appId = seedApplication();
        String claimId = seedVerifiedClaim();
        stubStatus = 200;
        stubBody = "{\"generatorId\":\"ai-service-structured-v1\","
                + "\"modelStatus\":\"CONFIGURED\",\"orderedClaimIds\":[\""
                + claimId + "\",\"" + claimId + "\"]}";

        assertThatThrownBy(() -> serviceWithAiSelector().generate(
                USER, appId, new MaterialGenerationService.GenerateCommand(
                        ApplicationVersionKind.RESUME, null)))
                .isInstanceOf(BusinessException.class)
                .satisfies(ex -> assertThat(((BusinessException) ex).errorCode())
                        .isEqualTo(ApiErrorCode.INTERNAL_ERROR));

        assertThat(store.findVersions(USER, appId)).hasSize(1);
    }

    @Test
    @DisplayName("端到端：AI 选择合法 → 服务端组装 version + refs（正文不由 AI 提供）")
    void validAiSelectionProducesServerAssembledMaterial() {
        long appId = seedApplication();
        String claimId = seedVerifiedClaim();
        stubStatus = 200;
        stubBody = "{\"generatorId\":\"ai-service-structured-v1\","
                + "\"modelStatus\":\"CONFIGURED\",\"orderedClaimIds\":[\"" + claimId + "\"]}";

        MaterialGenerationService.GenerationOutcome outcome = serviceWithAiSelector().generate(
                USER, appId, new MaterialGenerationService.GenerateCommand(
                        ApplicationVersionKind.RESUME, null));

        assertThat(outcome.version().generator())
                .isEqualTo("generation:ai-service-structured-v1");
        assertThat(outcome.version().content()).contains("- 熟悉 Java\n");
        assertThat(outcome.refs()).hasSize(1);
        assertThat(outcome.refs().get(0).claimId()).isEqualTo(claimId);
    }

    @Test
    @DisplayName("端到端：NOT_CONFIGURED 时不创建版本与引用（503 映射）")
    void notConfiguredCreatesNoVersion() {
        long appId = seedApplication();
        seedVerifiedClaim();
        stubStatus = 503;
        stubBody = "{\"code\":9003,\"message\":\"NOT_CONFIGURED\",\"details\":[]}";

        assertThatThrownBy(() -> serviceWithAiSelector().generate(
                USER, appId, new MaterialGenerationService.GenerateCommand(
                        ApplicationVersionKind.RESUME, null)))
                .isInstanceOf(BusinessException.class)
                .satisfies(ex -> assertThat(((BusinessException) ex).errorCode())
                        .isEqualTo(ApiErrorCode.GENERATION_MODEL_NOT_CONFIGURED));

        assertThat(store.findVersions(USER, appId)).hasSize(1);
    }
}
