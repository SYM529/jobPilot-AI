package com.jobpilot.resume.config;

import java.nio.file.Path;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.web.client.RestClient;

import jakarta.servlet.MultipartConfigElement;

import java.time.Clock;

import com.jobpilot.aitask.repository.AiTaskRepository;
import com.jobpilot.claim.service.ClaimService;
import com.jobpilot.match.parse.InternalCallSigner;
import com.jobpilot.resume.extract.AiServiceResumeFactExtractor;
import com.jobpilot.resume.extract.ExtractionHistoryService;
import com.jobpilot.resume.extract.ExtractionTaskRegistry;
import com.jobpilot.resume.extract.ResumeFactExtractionService;
import com.jobpilot.resume.extract.ResumeFactExtractor;
import com.jobpilot.resume.parse.AiServiceResumeTextExtractor;
import com.jobpilot.resume.parse.DisabledResumeTextExtractor;
import com.jobpilot.resume.parse.ResumeTextExtractor;
import com.jobpilot.resume.repository.ResumeRepository;
import com.jobpilot.resume.repository.ResumeVersionRepository;
import com.jobpilot.resume.service.ResumeService;
import com.jobpilot.resume.service.ResumeOverviewService;
import com.jobpilot.resume.service.ResumeUploadValidator;
import com.jobpilot.resume.service.ResumeVersionClaimService;
import com.jobpilot.resume.storage.LocalResumeStorage;
import com.jobpilot.resume.storage.ResumeStorage;

/**
 * 简历模块装配（E.3-A）。
 *
 * <p><b>存储根目录</b>：{@code app.resume.storage-root}（默认 {@code var/resumes}）。
 * 解析为<b>绝对规范化路径</b>后交给 {@link LocalResumeStorage}；该目录不在 Web 静态资源
 * 目录内，也不进 Git（{@code var/} 已排除，见报告）。
 *
 * <p><b>上传大小</b>：通过 {@link MultipartConfigElement} 下发（默认 11 MB 请求 / 10 MB 文件），
 * <b>不修改</b> {@code application.yml}。超出容器上限时由
 * {@code GlobalExceptionHandler} 映射为 400 40001，而不是 500。
 *
 * <p><b>解析器</b>：{@code app.ai.enabled=true}（默认）→ 调内部 AI 服务；
 * false → {@link DisabledResumeTextExtractor}（上传仍可用，解析如实失败）。
 */
@Configuration
@EnableConfigurationProperties({ResumeProperties.class, AiServiceProperties.class})
public class ResumeConfiguration {

    @Bean
    public ResumeStorage resumeStorage(ResumeProperties properties) {
        Path root = Path.of(properties.getStorageRoot()).toAbsolutePath().normalize();
        return new LocalResumeStorage(root);
    }

    @Bean
    public MultipartConfigElement resumeMultipartConfig(ResumeProperties properties) {
        return new MultipartConfigElement(
                "", properties.getMaxFileSizeBytes(), properties.getMaxRequestSizeBytes(), 0);
    }

    @Bean
    public RestClient aiServiceRestClient(AiServiceProperties properties) {
        SimpleClientHttpRequestFactory factory = new SimpleClientHttpRequestFactory();
        factory.setConnectTimeout(properties.getConnectTimeoutMs());
        factory.setReadTimeout(properties.getReadTimeoutMs());
        return RestClient.builder().requestFactory(factory).build();
    }

    /**
     * 真实解析（默认）：调内部 AI 服务（架构规定的解析归属）。
     *
     * <p><b>fail-closed</b>：内部 HMAC 密钥或 AI 地址缺失时返回
     * {@link DisabledResumeTextExtractor}——上传仍可用，解析如实记为
     * {@code extractor_disabled}，绝不会发出无签名的内部调用。
     */
    @Bean
    @ConditionalOnProperty(prefix = "app.ai", name = "enabled",
            havingValue = "true", matchIfMissing = true)
    public ResumeTextExtractor aiServiceTextExtractor(
            AiServiceProperties properties, RestClient aiServiceRestClient) {
        if (properties.getInternalSecret().isBlank() || properties.getBaseUrl().isBlank()) {
            return new DisabledResumeTextExtractor();
        }
        InternalCallSigner signer =
                new InternalCallSigner(properties.getInternalSecret(), Clock.systemUTC());
        return new AiServiceResumeTextExtractor(properties, aiServiceRestClient, signer);
    }

    /** 解析关闭：如实失败，不伪装成功。 */
    @Bean
    @ConditionalOnProperty(prefix = "app.ai", name = "enabled", havingValue = "false")
    public ResumeTextExtractor disabledTextExtractor() {
        return new DisabledResumeTextExtractor();
    }

    @Bean
    public ResumeUploadValidator resumeUploadValidator(ResumeProperties properties) {
        return new ResumeUploadValidator(properties);
    }

    @Bean
    public ResumeService resumeService(
            ResumeRepository resumeRepository,
            ResumeVersionRepository versionRepository,
            ResumeStorage resumeStorage,
            ResumeTextExtractor resumeTextExtractor,
            ResumeUploadValidator resumeUploadValidator,
            ResumeProperties properties) {
        return new ResumeService(resumeRepository, versionRepository, resumeStorage,
                resumeTextExtractor, resumeUploadValidator, properties);
    }

    /**
     * 简历只读视图组装（E.12）：版本数、最近版本、证据/事实数。
     *
     * <p>统计走 {@link com.jobpilot.resume.repository.ResumeStatsRepository} 的批量聚合，
     * 不做逐条版本查询（避免 N+1）。
     */
    @Bean
    public ResumeOverviewService resumeOverviewService(
            ResumeService resumeService,
            com.jobpilot.resume.repository.ResumeStatsRepository resumeStatsRepository) {
        return new ResumeOverviewService(resumeService, resumeStatsRepository);
    }

    /**
     * 版本 → 事实/证据关联（E.12）：只做三元组归属校验 + 转调事实层，
     * 不在此重写任何证据准入判断。
     */
    @Bean
    public ResumeVersionClaimService resumeVersionClaimService(
            ResumeService resumeService, ClaimService claimService) {
        return new ResumeVersionClaimService(resumeService, claimService);
    }

    // ------------------------------------------------------------------
    // 简历事实抽取（E.5-C）
    // ------------------------------------------------------------------

    /**
     * 事实抽取器：内部密钥齐备 → 真实调用（HMAC 签名）；否则如实降级。
     *
     * <p><b>fail-closed</b>：密钥为空时不创建签名调用路径，返回
     * {@link ResumeFactExtractor#disabled()}——任务记为 {@code not_configured}，
     * 绝不返回空候选冒充成功，也不出现"无签名调用内部接口"的旁路。
     */
    @Bean
    public ResumeFactExtractor resumeFactExtractor(
            AiServiceProperties properties, RestClient aiServiceRestClient) {
        if (properties.getInternalSecret().isBlank() || properties.getBaseUrl().isBlank()) {
            return ResumeFactExtractor.disabled();
        }
        InternalCallSigner signer =
                new InternalCallSigner(properties.getInternalSecret(), Clock.systemUTC());
        return new AiServiceResumeFactExtractor(properties, aiServiceRestClient, signer);
    }

    /** 抽取任务注册表（内存实现；当前进程的实时状态）。 */
    @Bean
    public ExtractionTaskRegistry extractionTaskRegistry() {
        return new ExtractionTaskRegistry(Clock.systemUTC());
    }

    /**
     * 抽取历史回放（{@code ai_tasks}）；失败/排队任务也可见，但只有内存任务可重试。
     *
     * <p>{@code app.persistence.mode=jdbc} 时重启后仍可读到已落库的抽取结果摘要。
     */
    @Bean
    public ExtractionHistoryService extractionHistoryService(AiTaskRepository aiTaskRepository) {
        return new ExtractionHistoryService(aiTaskRepository);
    }

    @Bean
    public ResumeFactExtractionService resumeFactExtractionService(
            ResumeVersionRepository versionRepository,
            ResumeFactExtractor resumeFactExtractor,
            ExtractionTaskRegistry extractionTaskRegistry,
            ClaimService claimService) {
        return new ResumeFactExtractionService(
                versionRepository, resumeFactExtractor, extractionTaskRegistry, claimService);
    }
}
