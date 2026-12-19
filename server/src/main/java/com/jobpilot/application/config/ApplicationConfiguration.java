package com.jobpilot.application.config;

import java.time.Clock;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionOperations;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.client.RestClient;

import com.jobpilot.application.repository.ApplicationMaterialRepository;
import com.jobpilot.application.repository.ApplicationProgressAuditLog;
import com.jobpilot.application.repository.ApplicationVersionRepository;
import com.jobpilot.application.repository.GenerationClaimRefRepository;
import com.jobpilot.application.service.AiServiceMaterialSelector;
import com.jobpilot.application.service.ApplicationService;
import com.jobpilot.application.service.ApplicationTrackingService;
import com.jobpilot.application.service.LocalTemplateMaterialGenerator;
import com.jobpilot.application.service.MaterialContentAssembler;
import com.jobpilot.application.service.MaterialExportService;
import com.jobpilot.application.service.MaterialGenerationService;
import com.jobpilot.application.service.MaterialGenerator;
import com.jobpilot.application.service.MaterialsOverviewService;
import com.jobpilot.application.verify.LlmSemanticReviewer;
import com.jobpilot.application.verify.MaterialVerifier;
import com.jobpilot.application.verify.SemanticReviewer;
import com.jobpilot.application.verify.StructuralSemanticReviewer;
import com.jobpilot.application.verify.VerificationProperties;
import com.jobpilot.approval.repository.ApprovalRepository;
import com.jobpilot.claim.service.ClaimService;
import com.jobpilot.job.repository.JobRepository;
import com.jobpilot.match.parse.InternalCallSigner;
import com.jobpilot.match.repository.JobMatchRepository;
import com.jobpilot.resume.config.AiServiceProperties;
import com.jobpilot.resume.repository.ResumeVersionRepository;

/**
 * 申请模块装配（E.6-A；E.6-B1-c 增加生成器切换）。
 *
 * <p><b>持久化边界（E.7-E 更新）</b>：材料版本与事实引用的实现由
 * {@code app.persistence.mode} 决定（{@code memory} 默认 / {@code jdbc}），
 * 具体 Bean 在 {@link com.jobpilot.config.PersistenceConfiguration} 中互斥装配；
 * 本类只依赖端口 {@link ApplicationMaterialRepository}，仓储实现<b>无模式分支</b>；
 * 仅生成服务的<b>事务执行器</b>按模式选择（{@code jdbc} 开启事务，{@code memory} 直接执行）。
 * {@code memory} 模式仍是进程内存、重启丢失；{@code jdbc} 模式需已执行 V16–V22 迁移。
 *
 * <p><b>生成器切换（E.6-B1-c）</b>：{@code app.generation.generator} 严格二选一，
 * 两个实现互斥装配：
 * <ul>
 *   <li>{@code local-template-v1}（<b>默认</b>）——E.6-B1-a/b 的本地确定性路径，
 *       行为零变化；</li>
 *   <li>{@code ai-service}——内部 FastAPI 结构化选择（HMAC）。<b>缺 base-url
 *       或 internal-secret 时启动即失败</b>（不静默降级为本地模板）；真实模型
 *       未配置时生成请求如实返回 503/50302（NOT_CONFIGURED）。</li>
 * </ul>
 * 非法取值由 {@link GenerationProperties} 在绑定阶段拒绝（启动失败）。
 */
@Configuration
@EnableConfigurationProperties({GenerationProperties.class, AiServiceProperties.class,
        VerificationProperties.class})
public class ApplicationConfiguration {

    /**
     * 本地确定性生成器（D8 已批准；明示非大模型，真实模型 NOT_CONFIGURED）。
     *
     * <p>默认装配；{@code app.generation.generator=ai-service} 时让位给 AI 选择器。
     */
    @Bean
    @ConditionalOnProperty(
            prefix = "app.generation", name = "generator",
            havingValue = GenerationProperties.GENERATOR_LOCAL_TEMPLATE, matchIfMissing = true)
    public MaterialGenerator localTemplateMaterialGenerator() {
        return new LocalTemplateMaterialGenerator();
    }

    /**
     * 内部 AI 服务结构化选择（E.6-B1-c）。
     *
     * <p><b>显式失败而非静默降级</b>：切到 AI 生成器但 {@code app.ai.base-url} /
     * {@code app.ai.internal-secret} 缺失时，<b>启动即抛异常</b>——否则运行期会
     * "以为在用 AI 选择，实际每个请求都失败或悄悄退回模板"，属于语义降级。
     *
     * <p>本 Bean 只做传输与结构解析；Claim 准入、正文组装、引用快照全部留在
     * Spring 侧（{@link MaterialGenerationService}），AI 服务无权写入任何数据。
     */
    @Bean
    @ConditionalOnProperty(
            prefix = "app.generation", name = "generator",
            havingValue = GenerationProperties.GENERATOR_AI_SERVICE)
    public MaterialGenerator aiServiceMaterialGenerator(
            AiServiceProperties properties, RestClient aiServiceRestClient) {
        if (properties.getBaseUrl() == null || properties.getBaseUrl().isBlank()) {
            throw new IllegalStateException(
                    "app.generation.generator=ai-service 需要配置 app.ai.base-url（不静默降级）");
        }
        if (properties.getInternalSecret() == null || properties.getInternalSecret().isBlank()) {
            throw new IllegalStateException(
                    "app.generation.generator=ai-service 需要配置 app.ai.internal-secret"
                            + "（内部 HMAC 签名；不静默降级为本地模板）");
        }
        InternalCallSigner signer =
                new InternalCallSigner(properties.getInternalSecret(), Clock.systemUTC());
        return new AiServiceMaterialSelector(properties, aiServiceRestClient, signer);
    }

    @Bean
    public MaterialGenerationService materialGenerationService(
            com.jobpilot.application.repository.ApplicationRepository applicationRepository,
            JobRepository jobRepository,
            ResumeVersionRepository resumeVersionRepository,
            JobMatchRepository jobMatchRepository,
            ClaimService claimService,
            ApplicationMaterialRepository applicationMaterialRepository,
            MaterialGenerator materialGenerator,
            com.jobpilot.match.service.MatchReportCodec matchReportCodec,
            PlatformTransactionManager transactionManager,
            @Value("${app.persistence.mode:memory}") String persistenceMode) {
        // AI 选择在准备阶段（事务外）；只有提交阶段写库，需要开启事务。
        TransactionOperations transactions = "jdbc".equalsIgnoreCase(persistenceMode)
                ? new TransactionTemplate(transactionManager)
                : null;
        return new MaterialGenerationService(
                applicationRepository, jobRepository, resumeVersionRepository,
                jobMatchRepository, claimService, applicationMaterialRepository,
                materialGenerator, new MaterialContentAssembler(),
                new com.jobpilot.application.service.JdTailoringService(),
                matchReportCodec,
                transactions);
    }

    @Bean
    public ApplicationService applicationService(
            com.jobpilot.application.repository.ApplicationRepository applicationRepository,
            JobRepository jobRepository,
            ResumeVersionRepository resumeVersionRepository,
            JobMatchRepository jobMatchRepository,
            ClaimService claimService,
            ApplicationMaterialRepository applicationMaterialRepository) {
        return new ApplicationService(
                applicationRepository, jobRepository, resumeVersionRepository,
                jobMatchRepository, claimService, applicationMaterialRepository);
    }

    /**
     * 材料核验（phase-d-claims-verifier §3）：独立只读复核，不写状态。
     *
     * <p>默认装配 {@link StructuralSemanticReviewer}；{@code app.verification.semantic-reviewer=llm}
     * 时让位给 T6 语义审查客户端。
     */
    @Bean
    @ConditionalOnProperty(
            prefix = "app.verification", name = "semantic-reviewer",
            havingValue = VerificationProperties.REVIEWER_STRUCTURAL, matchIfMissing = true)
    public SemanticReviewer structuralSemanticReviewer() {
        return new StructuralSemanticReviewer();
    }

    /**
     * T6 语义审查（阶段 D 第 7 项）：调内部 FastAPI，HMAC 签名。
     *
     * <p><b>显式失败而非静默降级</b>：切到 {@code llm} 但缺 base-url / internal-secret 时
     * 启动即失败。T6 模型本身 NOT_CONFIGURED 时核验结果为 UNCERTAIN（需人工审核），
     * 不会自动放行。
     */
    @Bean
    @ConditionalOnProperty(
            prefix = "app.verification", name = "semantic-reviewer",
            havingValue = VerificationProperties.REVIEWER_LLM)
    public SemanticReviewer llmSemanticReviewer(
            AiServiceProperties properties, RestClient aiServiceRestClient,
            @org.springframework.beans.factory.annotation.Autowired(required = false)
            com.jobpilot.ai.credential.AiCredentialResolver credentialResolver) {
        if (properties.getBaseUrl() == null || properties.getBaseUrl().isBlank()) {
            throw new IllegalStateException(
                    "app.verification.semantic-reviewer=llm 需要配置 app.ai.base-url（不静默降级）");
        }
        if (properties.getInternalSecret() == null || properties.getInternalSecret().isBlank()) {
            throw new IllegalStateException(
                    "app.verification.semantic-reviewer=llm 需要配置 app.ai.internal-secret"
                            + "（内部 HMAC 签名；不静默降级）");
        }
        InternalCallSigner signer =
                new InternalCallSigner(properties.getInternalSecret(), Clock.systemUTC());
        return new LlmSemanticReviewer(properties, aiServiceRestClient, signer, credentialResolver);
    }

    @Bean
    public MaterialVerifier materialVerifier(
            ApplicationVersionRepository applicationVersionRepository,
            GenerationClaimRefRepository generationClaimRefRepository,
            ClaimService claimService,
            SemanticReviewer semanticReviewer) {
        return new MaterialVerifier(
                applicationVersionRepository, generationClaimRefRepository,
                claimService, semanticReviewer, Clock.systemUTC());
    }

    /**
     * 材料工作区只读聚合（E.15）：只读取既有申请/职位/版本/引用/审批仓储，
     * 不写状态、不新增表。Clock 与既有内存仓储一致使用 {@link Clock#systemUTC()}。
     */
    @Bean
    public MaterialsOverviewService materialsOverviewService(
            com.jobpilot.application.repository.ApplicationRepository applicationRepository,
            JobRepository jobRepository,
            ApplicationMaterialRepository applicationMaterialRepository,
            ApprovalRepository approvalRepository,
            ClaimService claimService) {
        return new MaterialsOverviewService(
                applicationRepository, jobRepository, applicationMaterialRepository,
                approvalRepository, claimService, Clock.systemUTC());
    }

    /**
     * 申请跟踪服务（E.16）：用户报告进展（user_reported，写路径走父行锁 +
     * 条件更新 + 进展审计）与只读时间线。审计端口在
     * {@code PersistenceConfiguration} 按 persistence.mode 互斥装配。
     */
    @Bean
    public ApplicationTrackingService applicationTrackingService(
            com.jobpilot.application.repository.ApplicationRepository applicationRepository,
            ApplicationMaterialRepository applicationMaterialRepository,
            ApprovalRepository approvalRepository,
            com.jobpilot.approval.repository.ApprovalAuditRepository approvalAuditRepository,
            ApplicationProgressAuditLog applicationProgressAuditLog) {
        return new ApplicationTrackingService(
                applicationRepository, applicationMaterialRepository,
                approvalRepository, approvalAuditRepository,
                applicationProgressAuditLog, Clock.systemUTC());
    }

    /**
     * 材料版本导出（P0-1）：DOCX（POI）/ PDF（PDFBox + 内嵌 Noto Sans CJK），
     * 只做排版包装、不改写原文。无状态，单例即可。
     */
    @Bean
    public MaterialExportService materialExportService() {
        return new MaterialExportService();
    }

    /**
     * 面试准备（P1-4）：基于已确认事实 + 既有匹配报告的确定性问答草稿（只读，不落库）。
     */
    @Bean
    public com.jobpilot.application.service.InterviewPrepService interviewPrepService(
            com.jobpilot.application.repository.ApplicationRepository applicationRepository,
            JobRepository jobRepository,
            JobMatchRepository jobMatchRepository,
            com.jobpilot.match.service.MatchReportCodec matchReportCodec,
            ClaimService claimService) {
        return new com.jobpilot.application.service.InterviewPrepService(
                applicationRepository, jobRepository, jobMatchRepository,
                matchReportCodec, claimService);
    }

    /**
     * 投递跟进提醒 + 结果复盘（P1-5）：只读派生，不修改任何申请状态。
     */
    @Bean
    public com.jobpilot.application.service.FollowUpService followUpService(
            com.jobpilot.application.repository.ApplicationRepository applicationRepository,
            JobRepository jobRepository) {
        return new com.jobpilot.application.service.FollowUpService(
                applicationRepository, jobRepository, Clock.systemUTC());
    }
}
