package com.jobpilot.claim.config;

import java.time.Clock;

import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import com.jobpilot.claim.audit.ClaimAuditLog;
import com.jobpilot.claim.repository.ClaimEvidenceRepository;
import com.jobpilot.claim.repository.ClaimRepository;
import com.jobpilot.claim.service.ClaimBatchReviewService;
import com.jobpilot.claim.service.ClaimFamilyIdentityRegistry;
import com.jobpilot.claim.service.ClaimService;
import com.jobpilot.claim.service.ConfiguredClaimFamilyIdentityRegistry;
import com.jobpilot.claim.service.EvidenceLocationService;
import com.jobpilot.resume.repository.ResumeRepository;
import com.jobpilot.resume.repository.ResumeVersionRepository;

/**
 * 事实层装配（E.4-D）。
 *
 * <p><b>为什么没有"关闭开关"</b>：事实层是纯读 + 用户主动写（确认/拒绝），
 * 没有外部依赖、没有密钥、没有副作用启动成本。未配置任何东西时它就可用
 * （不过 {@code pending-identity-families} 为空 = 没有族被标为待定）。
 * 与匹配的"未配置密钥返回 503"不同：那里缺的是**能力**，这里缺的是**数据**。
 */
@Configuration
@EnableConfigurationProperties(ClaimProperties.class)
public class ClaimConfiguration {

    /**
     * 身份状态注册表。
     *
     * <p>默认实现是配置驱动（见 {@link ConfiguredClaimFamilyIdentityRegistry} 的说明）。
     * 若将来引入 family 表，只需在此换成 JDBC 实现，准入策略无需改动。
     */
    @Bean
    public ClaimFamilyIdentityRegistry claimFamilyIdentityRegistry(ClaimProperties properties) {
        return new ConfiguredClaimFamilyIdentityRegistry(properties.getPendingIdentityFamilies());
    }

    @Bean
    public ClaimService claimService(
            ClaimRepository claimRepository,
            ClaimEvidenceRepository claimEvidenceRepository,
            ClaimAuditLog claimAuditLog,
            ClaimFamilyIdentityRegistry claimFamilyIdentityRegistry) {
        return new ClaimService(
                claimRepository,
                claimEvidenceRepository,
                claimAuditLog,
                claimFamilyIdentityRegistry,
                Clock.systemUTC());
    }

    /**
     * 证据定位服务（E.5-E）：证据业务 ID → 原文位置/Claim 追溯。
     *
     * <p>放在事实层装配：证据行是事实模块的数据，简历版本/简历标题是只读依赖。
     */
    @Bean
    public EvidenceLocationService evidenceLocationService(
            ClaimEvidenceRepository claimEvidenceRepository,
            ClaimService claimService,
            ResumeVersionRepository resumeVersionRepository,
            ResumeRepository resumeRepository) {
        return new EvidenceLocationService(
                claimEvidenceRepository, claimService,
                resumeVersionRepository, resumeRepository);
    }

    /**
     * 批量审核服务（E.5-E）：独立 Bean，经代理逐条调用 ClaimService——
     * 每条各自持有事务，批量不绕过状态机。
     */
    @Bean
    public ClaimBatchReviewService claimBatchReviewService(ClaimService claimService) {
        return new ClaimBatchReviewService(claimService);
    }
}
