package com.jobpilot.ai.credential;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Clock;
import java.time.Instant;
import java.util.Base64;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/**
 * BYOK 服务层（E.24-A P1）：保存/掩码回显/删除/测试限流/未启用拦截。
 */
class AiCredentialServiceTest {

    private static final String KEK = Base64.getEncoder().encodeToString(new byte[32]);

    private AiCredentialProperties properties;
    private AiCredentialCipher cipher;
    private InMemoryAiCredentialRepository repository;
    private AiCredentialTestClient testClient;
    private BaseUrlPolicy baseUrlPolicy;
    private CredentialTestRateLimiter rateLimiter;
    private AiCredentialService service;

    @BeforeEach
    void setUp() {
        properties = new AiCredentialProperties();
        properties.setEnabled(true);
        cipher = AiCredentialCipher.fromSpec("c1", "c1:" + KEK);
        repository = new InMemoryAiCredentialRepository(Clock.systemUTC());
        testClient = (userId, provider, baseUrl, model, apiKey) ->
                new CredentialTestResult(true, 42L, model, "连接正常");
        baseUrlPolicy = new BaseUrlPolicy(properties);
        rateLimiter = new CredentialTestRateLimiter(Clock.systemUTC(), 5);
        service = new AiCredentialService(
                repository, cipher, properties, baseUrlPolicy, rateLimiter, testClient,
                Clock.systemUTC());
    }

    @Test
    void saveAndViewReturnsMaskedHintNotPlaintext() {
        service.save(7L, "openai_compatible", "https://8.8.8.8/v1", "m1", "sk-1234abcd");

        var view = service.view(7L);
        assertTrue(view.configured());
        assertEquals("…abcd", view.keyHint());
        assertEquals("m1", view.model());
        // 视图对象本身不包含明文（keyHint 只有末四位）
        assertFalse(view.toString().contains("sk-1234abcd"));
    }

    @Test
    void saveWithoutKeyReusesExistingSecret() {
        service.save(7L, "openai_compatible", "https://8.8.8.8/v1", "m1", "sk-original");

        service.save(7L, "openai_compatible", "https://8.8.8.8/v1", "m2", null);

        var view = service.view(7L);
        assertEquals("m2", view.model());
        assertEquals("…inal", view.keyHint());
    }

    @Test
    void firstSaveWithoutKeyRejected() {
        assertThrows(AiCredentialService.CredentialRejectedException.class,
                () -> service.save(7L, "openai_compatible", "https://8.8.8.8/v1", "m1", null));
    }

    @Test
    void deleteIsIdempotent() {
        service.save(7L, "openai_compatible", "https://8.8.8.8/v1", "m1", "sk-x");
        service.delete(7L);
        assertFalse(service.view(7L).configured());
        // 再次删除不抛异常
        assertFalse(service.delete(7L).configured());
    }

    @Test
    void privateBaseUrlRejectedOnSave() {
        assertThrows(BaseUrlPolicy.BaseUrlRejectedException.class,
                () -> service.save(7L, "openai_compatible", "http://127.0.0.1/v1", "m1", "sk-x"));
    }

    @Test
    void unsupportedProviderRejected() {
        assertThrows(AiCredentialService.CredentialRejectedException.class,
                () -> service.save(7L, "anthropic", "https://8.8.8.8/v1", "m1", "sk-x"));
    }

    @Test
    void disabledFeatureRejectsAllOperations() {
        properties.setEnabled(false);
        AiCredentialService disabled = new AiCredentialService(
                repository, null, properties, baseUrlPolicy, rateLimiter, testClient,
                Clock.systemUTC());

        assertThrows(AiCredentialService.CredentialFeatureDisabledException.class,
                () -> disabled.view(1L));
        assertThrows(AiCredentialService.CredentialFeatureDisabledException.class,
                () -> disabled.save(1L, "openai_compatible", "https://8.8.8.8/v1", "m", "k"));
        assertThrows(AiCredentialService.CredentialFeatureDisabledException.class,
                () -> disabled.delete(1L));
        assertThrows(AiCredentialService.CredentialFeatureDisabledException.class,
                () -> disabled.test(1L, "openai_compatible", "https://8.8.8.8/v1", "m", "k"));
    }

    @Test
    void testRateLimiterRejectsAfterLimit() {
        CredentialTestRateLimiter limiter = new CredentialTestRateLimiter(Clock.systemUTC(), 2);
        AiCredentialService limited = new AiCredentialService(
                repository, cipher, properties, baseUrlPolicy, limiter, testClient,
                Clock.systemUTC());

        assertNotNull(limited.test(1L, "openai_compatible", "https://8.8.8.8/v1", "m", "k"));
        assertNotNull(limited.test(1L, "openai_compatible", "https://8.8.8.8/v1", "m", "k"));
        assertThrows(AiCredentialService.CredentialTestRateLimitedException.class,
                () -> limited.test(1L, "openai_compatible", "https://8.8.8.8/v1", "m", "k"));
    }

    @Test
    void fingerprintIsStableAndDistinct() {
        assertEquals(AiCredentialService.fingerprint("sk-a"), AiCredentialService.fingerprint("sk-a"));
        assertFalse(AiCredentialService.fingerprint("sk-a").equals(
                AiCredentialService.fingerprint("sk-b")));
    }

    @Test
    void hintOnlyKeepsLastFour() {
        assertEquals("…abcd", AiCredentialService.hint("sk-1234abcd"));
        assertEquals("…", AiCredentialService.hint("abcd"));
    }

    @Test
    void resolverReturnsDecryptedCredential() {
        service.save(7L, "openai_compatible", "https://8.8.8.8/v1", "m1", "sk-resolved");
        AiCredentialResolver resolver =
                new AiCredentialResolver(repository, cipher, properties);

        var resolved = resolver.resolve(7L).orElseThrow();
        assertEquals("sk-resolved", resolved.apiKey());
        assertEquals("m1", resolved.model());
        // 日志表示脱敏
        assertFalse(resolved.toString().contains("sk-resolved"));
        assertTrue(resolver.isConfigured(7L));
        assertFalse(resolver.isConfigured(8L));
    }

    @Test
    void resolverReturnsEmptyWhenFeatureDisabled() {
        AiCredentialProperties disabled = new AiCredentialProperties();
        disabled.setEnabled(false);
        AiCredentialResolver resolver = new AiCredentialResolver(repository, cipher, disabled);
        assertTrue(resolver.resolve(7L).isEmpty());
    }

    @Test
    void timestampWrittenOnSave() {
        var view = service.save(7L, "openai_compatible", "https://8.8.8.8/v1", "m1", "sk-x");
        assertNotNull(view.updatedAt());
        assertTrue(view.updatedAt().isAfter(Instant.parse("2026-01-01T00:00:00Z")));
    }
}
