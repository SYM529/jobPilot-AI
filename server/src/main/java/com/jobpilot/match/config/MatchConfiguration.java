package com.jobpilot.match.config;

import java.time.Clock;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.web.client.RestClient;

import tools.jackson.databind.json.JsonMapper;

import com.jobpilot.claim.service.ClaimService;
import com.jobpilot.match.domain.MatchWeights;
import com.jobpilot.match.engine.MatchingEngine;
import com.jobpilot.match.fact.ClaimBackedEvidenceSource;
import com.jobpilot.match.fact.ResumeEvidenceSource;
import com.jobpilot.match.fact.TextResumeEvidenceSource;
import com.jobpilot.match.parse.AiServiceRequirementExtractor;
import com.jobpilot.match.parse.InternalCallSigner;
import com.jobpilot.match.parse.RequirementExtractor;
import com.jobpilot.match.repository.JobMatchRepository;
import com.jobpilot.match.repository.JdbcJobMatchRepository;
import com.jobpilot.match.service.MatchReportCodec;
import com.jobpilot.match.service.MatchNamingService;
import com.jobpilot.match.service.MatchService;
import com.jobpilot.resume.repository.ResumeRepository;
import com.jobpilot.resume.repository.ResumeVersionRepository;
import com.jobpilot.job.repository.JobRepository;

/**
 * 匹配模块装配（E.4-A）。
 *
 * <p><b>要求提取器是条件装配的核心</b>：
 * <ul>
 *   <li>{@code app.match.ai.base-url} 与 {@code app.match.ai.internal-secret} 都有值
 *       → {@link AiServiceRequirementExtractor}（真实调用 + HMAC 签名）；</li>
 *   <li>任一为空 → {@link RequirementExtractor#disabled()}：匹配接口返回 503，
 *       <b>不用默认密钥、不跳过签名、不返回空要求冒充成功</b>。</li>
 * </ul>
 *
 * <p><b>复用简历模块的 RestClient</b>：避免出现两个同类型 Bean 造成注入歧义；
 * 超时由 {@code app.ai.*} 统一控制。
 *
 * <p><b>JsonMapper</b>：匹配报告只含字符串/数值/record，不涉及日期类型，
 * 因此这里用独立实例（不注册 JavaTimeModule），行为与 Spring MVC 的 mapper 解耦，
 * 避免全局 Jackson 配置变化影响已落库报告的可读性。
 */
@Configuration
@EnableConfigurationProperties(MatchProperties.class)
public class MatchConfiguration {

    @Bean
    public MatchWeights matchWeights(MatchProperties properties) {
        return properties.getWeights().toDomain();
    }

    @Bean
    public MatchingEngine matchingEngine(MatchWeights matchWeights) {
        return new MatchingEngine(matchWeights);
    }

    /**
     * 证据来源：默认简历原文（行为与 E.4-A/B/C1 一致）。
     *
     * <p>两个实现互斥装配，{@code app.match.evidence-source=claims} 时切换到事实层。
     * <b>绝不并存</b>——两个同类型 Bean 会让注入产生歧义，也会让人说不清
     * "报告里的证据到底来自哪"。非法值由 {@link MatchProperties} 在绑定阶段拒绝。
     */
    @Bean
    @ConditionalOnProperty(
            prefix = "app.match", name = "evidence-source",
            havingValue = MatchProperties.EVIDENCE_SOURCE_RESUME_TEXT, matchIfMissing = true)
    public ResumeEvidenceSource resumeEvidenceSource(
            ResumeRepository resumes, ResumeVersionRepository versions) {
        return new TextResumeEvidenceSource(resumes, versions);
    }

    /** 证据来源：Claim / Evidence 事实层（只消费已确认、非身份待定、同族最新版本的事实）。 */
    @Bean
    @ConditionalOnProperty(
            prefix = "app.match", name = "evidence-source",
            havingValue = MatchProperties.EVIDENCE_SOURCE_CLAIMS)
    public ResumeEvidenceSource claimBackedEvidenceSource(
            ResumeRepository resumes,
            ResumeVersionRepository versions,
            ClaimService claimService) {
        return new ClaimBackedEvidenceSource(resumes, versions, claimService);
    }

    @Bean
    public RequirementExtractor requirementExtractor(
            MatchProperties properties, RestClient aiServiceRestClient) {
        if (!properties.getAi().isConfigured()) {
            return RequirementExtractor.disabled();
        }
        InternalCallSigner signer =
                new InternalCallSigner(properties.getAi().getInternalSecret(), Clock.systemUTC());
        return new AiServiceRequirementExtractor(properties, aiServiceRestClient, signer);
    }

    @Bean
    public MatchReportCodec matchReportCodec() {
        return new MatchReportCodec(JsonMapper.builder().build());
    }

    @Bean
    public MatchService matchService(
            JobRepository jobRepository,
            ResumeEvidenceSource resumeEvidenceSource,
            RequirementExtractor requirementExtractor,
            JobMatchRepository jobMatchRepository,
            MatchingEngine matchingEngine,
            MatchReportCodec matchReportCodec,
            MatchWeights matchWeights) {
        return new MatchService(
                jobRepository, resumeEvidenceSource, requirementExtractor, jobMatchRepository,
                matchingEngine, matchReportCodec, matchWeights);
    }

    /**
     * 匹配结果的展示名称装配（E.14）。
     *
     * <p>只读、与评分链路分离：名称来自 jobs / resume_versions / resumes 的租户内查询，
     * 取不到就是 {@code null}，不用 id 冒充标题。
     */
    @Bean
    public MatchNamingService matchNamingService(
            JobRepository jobRepository,
            com.jobpilot.resume.repository.ResumeVersionRepository resumeVersionRepository,
            com.jobpilot.resume.repository.ResumeRepository resumeRepository) {
        return new MatchNamingService(jobRepository, resumeVersionRepository, resumeRepository);
    }
}
