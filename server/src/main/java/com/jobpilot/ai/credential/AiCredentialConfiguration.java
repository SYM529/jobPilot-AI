package com.jobpilot.ai.credential;

import java.time.Clock;

import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.web.client.RestClient;

import com.jobpilot.match.parse.InternalCallSigner;
import com.jobpilot.resume.config.AiServiceProperties;

/**
 * BYOK 组件装配（E.24-A）。
 *
 * <p>仓储 Bean 在 {@code PersistenceConfiguration} 中按 memory/jdbc 互斥注册；
 * 本类负责加密器、策略、限流与服务层。
 *
 * <p><b>fail-closed</b>：{@code enabled=true} 且 KEK 缺失/非法 ⇒ 构造加密器抛异常，
 * 应用启动失败；不允许"加密能力缺失但接口照常开放"。
 * {@code enabled=false} 时加密器 Bean 不注册，服务层与解析器以 null cipher 运行，
 * 任何对外操作在 {@code ensureEnabled()} 处被拦截为 501，不会触达加解密。
 */
@Configuration
@EnableConfigurationProperties(AiCredentialProperties.class)
public class AiCredentialConfiguration {

    @Bean
    @ConditionalOnProperty(prefix = "app.ai.credential", name = "enabled", havingValue = "true")
    public AiCredentialCipher aiCredentialCipher(AiCredentialProperties properties) {
        return AiCredentialCipher.fromSpec(properties.getKekActiveKid(), properties.getKekKeys());
    }

    @Bean
    public BaseUrlPolicy baseUrlPolicy(AiCredentialProperties properties) {
        return new BaseUrlPolicy(properties);
    }

    @Bean
    public CredentialTestRateLimiter credentialTestRateLimiter(AiCredentialProperties properties) {
        return new CredentialTestRateLimiter(
                Clock.systemUTC(), properties.getTestRateLimitPerMinute());
    }

    @Bean
    public AiCredentialTestClient aiCredentialTestClient(
            AiServiceProperties aiServiceProperties, RestClient aiServiceRestClient) {
        if (aiServiceProperties.getInternalSecret().isBlank()
                || aiServiceProperties.getBaseUrl().isBlank()) {
            // 无内部密钥：测试能力如实不可用（不会发出无签名请求）
            return (userId, provider, baseUrl, model, apiKey) ->
                    CredentialTestResult.failure("连接测试能力未配置（内部鉴权未启用）");
        }
        InternalCallSigner signer =
                new InternalCallSigner(aiServiceProperties.getInternalSecret(), Clock.systemUTC());
        return new HttpAiCredentialTestClient(aiServiceProperties, aiServiceRestClient, signer);
    }

    @Bean
    public AiCredentialService aiCredentialService(
            AiCredentialRepository repository,
            AiCredentialProperties properties,
            BaseUrlPolicy baseUrlPolicy,
            CredentialTestRateLimiter rateLimiter,
            AiCredentialTestClient testClient,
            ObjectProvider<AiCredentialCipher> cipherProvider) {
        return new AiCredentialService(
                repository, cipherProvider.getIfAvailable(), properties,
                baseUrlPolicy, rateLimiter, testClient, Clock.systemUTC());
    }

    @Bean
    public AiCredentialResolver aiCredentialResolver(
            AiCredentialRepository repository,
            AiCredentialProperties properties,
            ObjectProvider<AiCredentialCipher> cipherProvider) {
        return new AiCredentialResolver(repository, cipherProvider.getIfAvailable(), properties);
    }
}
