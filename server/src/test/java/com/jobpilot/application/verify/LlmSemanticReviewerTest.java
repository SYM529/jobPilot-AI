package com.jobpilot.application.verify;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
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
import org.springframework.web.client.RestClient;

import com.jobpilot.ai.credential.AiCredentialCipher;
import com.jobpilot.ai.credential.AiCredentialProperties;
import com.jobpilot.ai.credential.AiCredentialRepository;
import com.jobpilot.ai.credential.AiCredentialResolver;
import com.jobpilot.ai.credential.AiCredentialService;
import com.jobpilot.ai.credential.InMemoryAiCredentialRepository;
import com.jobpilot.application.domain.ApplicationVersion;
import com.jobpilot.application.domain.ApplicationVersionCause;
import com.jobpilot.application.domain.ApplicationVersionKind;
import com.jobpilot.application.domain.GenerationClaimRef;
import com.jobpilot.application.domain.GenerationClaimRefRole;
import com.jobpilot.claim.domain.Claim;
import com.jobpilot.claim.domain.ClaimEvidence;
import com.jobpilot.claim.domain.ClaimIdentityStatus;
import com.jobpilot.claim.domain.ClaimIds;
import com.jobpilot.claim.domain.ClaimSourceType;
import com.jobpilot.claim.domain.ClaimType;
import com.jobpilot.claim.domain.ClaimVerificationStatus;
import com.jobpilot.claim.domain.EvidenceType;
import com.jobpilot.claim.domain.StatementSource;
import com.jobpilot.claim.service.ClaimService;
import com.jobpilot.match.parse.InternalCallSigner;
import com.jobpilot.resume.config.AiServiceProperties;
import com.sun.net.httpserver.Headers;
import com.sun.net.httpserver.HttpServer;

/**
 * T6 语义审查客户端测试（阶段 D 第 7 项 Verifier）。
 *
 * <p>JDK 内置 {@link HttpServer} 作桩，覆盖：
 * <ul>
 *   <li>MUST_FIX 映射 + 请求契约（只含 kind/content/引用事实；不含 evidenceId）；</li>
 *   <li>HMAC 签名可被独立重算（协议与既有内部调用一致）；</li>
 *   <li>NOT_CONFIGURED（503/9003）→ UNCERTAIN，不自动放行；</li>
 *   <li>响应结构违约、状态与明细矛盾、网络失败 → UNCERTAIN；</li>
 *   <li>没有可审查事实 → 不发请求，直接 UNCERTAIN。</li>
 * </ul>
 */
class LlmSemanticReviewerTest {

    private static final long USER = 7L;

    private static final String SECRET = "t6-spring-test-secret";

    private static final String PATH = "/api/v1/verification/semantic";

    private static final Instant NOW = Instant.parse("2026-12-06T09:00:00Z");

    private HttpServer server;

    private LlmSemanticReviewer reviewer;

    private final AtomicReference<String> capturedBody = new AtomicReference<>();

    private final AtomicReference<Headers> capturedHeaders = new AtomicReference<>();

    private volatile int stubStatus = 200;

    private volatile String stubBody = "";

    @BeforeEach
    void setUp() throws IOException {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext(PATH, exchange -> {
            byte[] request = exchange.getRequestBody().readAllBytes();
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
        InternalCallSigner signer =
                new InternalCallSigner(SECRET, Clock.fixed(NOW, ZoneOffset.UTC));
        reviewer = new LlmSemanticReviewer(properties, RestClient.builder().build(), signer);
    }

    @AfterEach
    void tearDown() {
        if (server != null) {
            server.stop(0);
        }
    }

    @Test
    @DisplayName("MUST_FIX 映射；请求只含正文与引用事实，HMAC 可独立重算")
    void mustFixMapsAndSignsRequest() {
        stubBody = """
                {"reviewerId":"ai-service-semantic-v1","modelStatus":"CONFIGURED",
                 "mode":"LLM","status":"MUST_FIX",
                 "issues":[{"location":"第 2 行","problem":"参与写成主导","severity":"must_fix",
                            "fix":"改回参与"}],
                 "note":"存在范围夸大"}
                """;

        VerificationReport.SemanticReview review = reviewer.review(
                USER, version("尊敬的招聘负责人：\n- 熟悉 Java\n"),
                List.of(ref()), List.of(traceItem()), false);

        assertThat(review.mode()).isEqualTo(VerificationReport.SemanticMode.LLM);
        assertThat(review.status()).isEqualTo(VerificationReport.SemanticReviewStatus.MUST_FIX);
        assertThat(review.issues()).hasSize(1);
        assertThat(review.issues().get(0).severity()).isEqualTo("must_fix");

        String body = capturedBody.get();
        assertThat(body).contains("\"kind\":\"cover\"");
        assertThat(body).contains("\"content\":");
        assertThat(body).contains("熟悉 Java");
        assertThat(body).doesNotContain("ev1");

        Headers headers = capturedHeaders.get();
        String timestamp = headers.getFirst(InternalCallSigner.HEADER_TIMESTAMP);
        String nonce = headers.getFirst(InternalCallSigner.HEADER_NONCE);
        String userId = headers.getFirst(InternalCallSigner.HEADER_USER_ID);
        String signature = headers.getFirst(InternalCallSigner.HEADER_SIGNATURE);
        assertThat(userId).isEqualTo("7");
        String expected = InternalCallSigner.sign(
                SECRET, "POST", PATH, timestamp, nonce,
                body.getBytes(StandardCharsets.UTF_8), "7");
        assertThat(signature).isEqualTo(expected);
    }

    @Test
    @DisplayName("NOT_CONFIGURED（503/9003）→ UNCERTAIN，不自动放行")
    void notConfiguredBecomesUncertain() {
        stubStatus = 503;
        stubBody = "{\"code\":9003,\"message\":\"NOT_CONFIGURED\",\"details\":[]}";

        VerificationReport.SemanticReview review = reviewer.review(
                USER, version("正文"), List.of(ref()), List.of(traceItem()), false);

        assertThat(review.status()).isEqualTo(VerificationReport.SemanticReviewStatus.UNCERTAIN);
        assertThat(review.note()).contains("NOT_CONFIGURED");
        assertThat(review.issues()).isEmpty();
    }

    @Test
    @DisplayName("响应结构违约（多余字段）→ UNCERTAIN")
    void extraFieldBecomesUncertain() {
        stubBody = """
                {"reviewerId":"x","modelStatus":"CONFIGURED","mode":"LLM","status":"CLEAN",
                 "issues":[],"note":"ok","content":"改写后的正文"}
                """;

        VerificationReport.SemanticReview review = reviewer.review(
                USER, version("正文"), List.of(ref()), List.of(traceItem()), false);

        assertThat(review.status()).isEqualTo(VerificationReport.SemanticReviewStatus.UNCERTAIN);
    }

    @Test
    @DisplayName("MUST_FIX 但无问题明细 → UNCERTAIN（不信任审查输出）")
    void mustFixWithoutIssuesBecomesUncertain() {
        stubBody = """
                {"reviewerId":"x","modelStatus":"CONFIGURED","mode":"LLM","status":"MUST_FIX",
                 "issues":[],"note":"没有明细"}
                """;

        VerificationReport.SemanticReview review = reviewer.review(
                USER, version("正文"), List.of(ref()), List.of(traceItem()), false);

        assertThat(review.status()).isEqualTo(VerificationReport.SemanticReviewStatus.UNCERTAIN);
    }

    @Test
    @DisplayName("没有可审查事实 → 不发请求，直接 UNCERTAIN")
    void noFactsSkipsHttp() {
        VerificationReport.SemanticReview review = reviewer.review(
                USER, version("正文"), List.of(), List.of(), false);

        assertThat(review.status()).isEqualTo(VerificationReport.SemanticReviewStatus.UNCERTAIN);
        assertThat(capturedBody.get()).isNull();
    }

    @Test
    @DisplayName("网络不可达 → UNCERTAIN")
    void networkFailureBecomesUncertain() {
        server.stop(0);

        VerificationReport.SemanticReview review = reviewer.review(
                USER, version("正文"), List.of(ref()), List.of(traceItem()), false);

        assertThat(review.status()).isEqualTo(VerificationReport.SemanticReviewStatus.UNCERTAIN);
    }

    @Test
    @DisplayName("BYOK：已配置个人密钥时，签名请求体携带 credential")
    void byokCredentialIsInjectedIntoBody() {
        String kek = java.util.Base64.getEncoder().encodeToString(new byte[32]);
        AiCredentialProperties credProps = new AiCredentialProperties();
        credProps.setEnabled(true);
        AiCredentialCipher cipher = AiCredentialCipher.fromSpec("c1", "c1:" + kek);
        AiCredentialRepository repository = new InMemoryAiCredentialRepository(
                Clock.fixed(NOW, ZoneOffset.UTC));
        var encrypted = cipher.encrypt("sk-user-secret", USER, "openai_compatible");
        repository.save(new AiCredentialRepository.SecretDraft(
                USER, "openai_compatible", "https://api.deepseek.com/v1", "deepseek-chat",
                encrypted.ciphertext(), encrypted.iv(), encrypted.keyVersion(),
                AiCredentialService.fingerprint("sk-user-secret"),
                AiCredentialService.hint("sk-user-secret"), NOW));
        AiCredentialResolver resolver = new AiCredentialResolver(repository, cipher, credProps);

        // 重新指向本桩：四参构造用空 properties，需显式覆盖 baseUrl
        stubBody = """
                {"reviewerId":"ai-service-semantic-v1","modelStatus":"CONFIGURED",
                 "mode":"LLM","status":"CLEAN","issues":[],"note":"ok"}
                """;
        AiServiceProperties properties = new AiServiceProperties();
        properties.setBaseUrl("http://127.0.0.1:" + server.getAddress().getPort());
        reviewer = new LlmSemanticReviewer(
                properties, RestClient.builder().build(),
                new InternalCallSigner(SECRET, Clock.fixed(NOW, ZoneOffset.UTC)), resolver);

        VerificationReport.SemanticReview review = reviewer.review(
                USER, version("正文"), List.of(ref()), List.of(traceItem()), false);

        assertThat(review.status()).isEqualTo(VerificationReport.SemanticReviewStatus.CLEAN);
        String body = capturedBody.get();
        assertThat(body).contains("\"credential\"");
        assertThat(body).contains("\"apiKey\":\"sk-user-secret\"");
        assertThat(body).contains("\"model\":\"deepseek-chat\"");
        assertThat(body).contains("\"baseUrl\":\"https://api.deepseek.com/v1\"");
    }

    @Test
    @DisplayName("BYOK：未配置个人密钥时不注入 credential（保持旧行为）")
    void byokAbsentCredentialLeavesBodyWithoutCredential() {
        String kek = java.util.Base64.getEncoder().encodeToString(new byte[32]);
        AiCredentialProperties credProps = new AiCredentialProperties();
        credProps.setEnabled(true);
        AiCredentialCipher cipher = AiCredentialCipher.fromSpec("c1", "c1:" + kek);
        AiCredentialRepository repository = new InMemoryAiCredentialRepository(
                Clock.fixed(NOW, ZoneOffset.UTC));
        AiCredentialResolver resolver = new AiCredentialResolver(repository, cipher, credProps);
        AiServiceProperties properties = new AiServiceProperties();
        properties.setBaseUrl("http://127.0.0.1:" + server.getAddress().getPort());
        reviewer = new LlmSemanticReviewer(
                properties, RestClient.builder().build(),
                new InternalCallSigner(SECRET, Clock.fixed(NOW, ZoneOffset.UTC)), resolver);

        stubBody = """
                {"reviewerId":"ai-service-semantic-v1","modelStatus":"CONFIGURED",
                 "mode":"LLM","status":"CLEAN","issues":[],"note":"ok"}
                """;
        reviewer.review(USER, version("正文"), List.of(ref()), List.of(traceItem()), false);

        assertThat(capturedBody.get()).doesNotContain("\"credential\"");
    }

    // ------------------------------------------------------------------
    // 夹具
    // ------------------------------------------------------------------

    private static ApplicationVersion version(String content) {
        return new ApplicationVersion(
                1, USER, 9, 1, ApplicationVersionKind.COVER, content,
                ClaimIds.sha256Hex(content), ApplicationVersionCause.CREATE, "test", NOW);
    }

    private static GenerationClaimRef ref() {
        return new GenerationClaimRef(
                1, USER, 1, 0, "c1", "ev1", GenerationClaimRefRole.PRIMARY, NOW);
    }

    private static ClaimService.TraceItem traceItem() {
        String text = "熟悉 Java";
        Claim claim = new Claim(
                1, USER, "cf1", "c1", 1, ClaimType.SKILL, text,
                ClaimIds.sha256Hex(text), ClaimSourceType.RESUME_PARSED,
                ClaimVerificationStatus.VERIFIED, null, null, NOW, NOW, null);
        ClaimEvidence evidence = new ClaimEvidence(
                1, USER, "c1", "cf1", null, "ev1", EvidenceType.USER_STATEMENT, text,
                null, StatementSource.REVIEW_QUEUE, NOW, 1L,
                null, null, null, null, NOW, null);
        return new ClaimService.TraceItem(
                claim, List.of(evidence), ClaimIdentityStatus.CONFIRMED);
    }
}
