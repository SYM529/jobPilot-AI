package com.jobpilot.ai.credential.web;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Clock;
import java.util.Base64;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.mock.web.MockHttpServletRequest;

import com.jobpilot.ai.credential.AiCredentialProperties;
import com.jobpilot.ai.credential.AiCredentialService;
import com.jobpilot.ai.credential.AiCredentialTestClient;
import com.jobpilot.ai.credential.BaseUrlPolicy;
import com.jobpilot.ai.credential.CredentialTestRateLimiter;
import com.jobpilot.ai.credential.CredentialTestResult;
import com.jobpilot.ai.credential.InMemoryAiCredentialRepository;
import com.jobpilot.ai.credential.AiCredentialCipher;
import com.jobpilot.common.exception.BusinessException;
import com.jobpilot.user.service.CurrentUserProvider;

/**
 * BYOK 端点映射测试（E.24-A P1）：Controller 只做"身份取用 + 异常映射"。
 *
 * <p>不启动 Spring：直接构造 Controller，用桩 {@link CurrentUserProvider} 与
 * 内存仓储，验证服务层异常 → 错误码的转换与掩码回显契约。
 */
class AiCredentialControllerTest {

    private static final long USER = 7L;

    private AiCredentialProperties properties;
    private AiCredentialService service;
    private AiCredentialController controller;

    @BeforeEach
    void setUp() {
        properties = new AiCredentialProperties();
        properties.setEnabled(true);
        AiCredentialCipher cipher = AiCredentialCipher.fromSpec(
                "c1", "c1:" + Base64.getEncoder().encodeToString(new byte[32]));
        InMemoryAiCredentialRepository repository =
                new InMemoryAiCredentialRepository(Clock.systemUTC());
        AiCredentialTestClient testClient = (userId, provider, baseUrl, model, apiKey) ->
                new CredentialTestResult(true, 1L, model, "连接正常");
        service = new AiCredentialService(
                repository, cipher, properties, new BaseUrlPolicy(properties),
                new CredentialTestRateLimiter(Clock.systemUTC(), 5), testClient,
                Clock.systemUTC());
        CurrentUserProvider userProvider = () -> USER;
        controller = new AiCredentialController(service, userProvider);
    }

    @Test
    void saveReturnsMaskedView() {
        ResponseEntity<?> response = controller.save(
                new AiCredentialController.CredentialRequest(
                        "openai_compatible", "https://8.8.8.8/v1", "m1", "sk-1234abcd"),
                new MockHttpServletRequest());

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.OK);
        String body = response.getBody().toString();
        assertThat(body).doesNotContain("sk-1234abcd");
        assertThat(body).contains("…abcd");
    }

    @Test
    void privateBaseUrlMapsTo42214() {
        assertThatThrownBy(() -> controller.save(
                new AiCredentialController.CredentialRequest(
                        "openai_compatible", "http://127.0.0.1/v1", "m1", "sk-x"),
                new MockHttpServletRequest()))
                .isInstanceOf(BusinessException.class)
                .satisfies(ex -> {
                    BusinessException business = (BusinessException) ex;
                    assertThat(business.httpStatus()).isEqualTo(HttpStatus.UNPROCESSABLE_ENTITY);
                    assertThat(business.errorCode().code()).isEqualTo(42214);
                });
    }

    @Test
    void unsupportedProviderMapsTo400() {
        assertThatThrownBy(() -> controller.save(
                new AiCredentialController.CredentialRequest(
                        "anthropic", "https://8.8.8.8/v1", "m1", "sk-x"),
                new MockHttpServletRequest()))
                .isInstanceOf(BusinessException.class)
                .satisfies(ex -> {
                    BusinessException business = (BusinessException) ex;
                    assertThat(business.httpStatus()).isEqualTo(HttpStatus.BAD_REQUEST);
                });
    }

    @Test
    void testFailureReturnsHttp200WithOkFalse() {
        AiCredentialProperties props = new AiCredentialProperties();
        props.setEnabled(true);
        AiCredentialCipher cipher = AiCredentialCipher.fromSpec(
                "c1", "c1:" + Base64.getEncoder().encodeToString(new byte[32]));
        InMemoryAiCredentialRepository repository =
                new InMemoryAiCredentialRepository(Clock.systemUTC());
        AiCredentialTestClient failingClient = (userId, provider, baseUrl, model, apiKey) ->
                CredentialTestResult.failure("模型服务商返回 HTTP 401");
        AiCredentialService failingService = new AiCredentialService(
                repository, cipher, props, new BaseUrlPolicy(props),
                new CredentialTestRateLimiter(Clock.systemUTC(), 5), failingClient,
                Clock.systemUTC());
        AiCredentialController failingController =
                new AiCredentialController(failingService, () -> USER);

        ResponseEntity<?> response = failingController.test(
                new AiCredentialController.CredentialRequest(
                        "openai_compatible", "https://8.8.8.8/v1", "m1", "sk-x"),
                new MockHttpServletRequest());

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(response.getBody().toString()).contains("模型服务商返回 HTTP 401");
    }
}
