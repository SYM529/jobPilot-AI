package com.jobpilot.review.config;

import java.time.Clock;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.jdbc.core.JdbcTemplate;

import com.jobpilot.application.repository.ApplicationMaterialRepository;
import com.jobpilot.application.repository.ApplicationRepository;
import com.jobpilot.claim.service.ClaimService;
import com.jobpilot.config.PersistenceProperties;
import com.jobpilot.review.repository.ClaimReviewJdbcRepository;
import com.jobpilot.review.repository.ClaimReviewRepository;
import com.jobpilot.review.repository.InMemoryClaimReviewRepository;
import com.jobpilot.review.service.ClaimReviewService;

/**
 * 复核工作流持久化装配（E.20-F-S / E.20-G）。
 *
 * <h2>按模式装配</h2>
 * <ul>
 *   <li>{@code persistence=memory}（<b>默认</b>，未配置时即此值）：装配内存实现，
 *       <b>重启即丢失</b>——界面/报告必须如实标注，不得表现为"已永久记录"；</li>
 *   <li>{@code persistence=jdbc}：装配 {@link ClaimReviewJdbcRepository}（V19 两表）。
 *       缺 {@code JdbcTemplate}（即缺 DataSource）时 Bean 依赖不满足 →
 *       <b>启动失败（fail-closed）</b>，绝不静默退回内存实现；迁移未执行时，
 *       首次 SQL 报错（表不存在），同样不会退回内存。</li>
 * </ul>
 * <p>{@link ClaimReviewService} 两种模式都装配（仓储实现由模式决定）；
 * JDBC 侧的前置条件：V19 迁移已执行 + 真库联调验证（E.20-G 阶段仅静态交付，未执行）。
 */
@Configuration
public class ReviewConfiguration {

    @Bean
    @ConditionalOnProperty(
            prefix = "app.persistence", name = "mode",
            havingValue = PersistenceProperties.MODE_MEMORY, matchIfMissing = true)
    public ClaimReviewRepository memoryClaimReviewRepository() {
        return new InMemoryClaimReviewRepository();
    }

    /** JDBC 模式（E.20-G）：V19 两表；缺 JdbcTemplate 即启动失败（fail-closed）。 */
    @Bean
    @ConditionalOnProperty(
            prefix = "app.persistence", name = "mode",
            havingValue = PersistenceProperties.MODE_JDBC)
    public ClaimReviewRepository jdbcClaimReviewRepository(JdbcTemplate jdbcTemplate) {
        return new ClaimReviewJdbcRepository(jdbcTemplate, Clock.systemUTC());
    }

    /**
     * 服务两种模式共用：仓储实现由上面的模式条件决定。
     * memory 分支不再限定条件——由仓储 Bean 的存在性自然区分
     * （jdbc 模式下内存仓储 Bean 不存在，此处的依赖注入取 JDBC 实现）。
     */
    @Bean
    public ClaimReviewService claimReviewService(
            ClaimReviewRepository reviewRepository,
            ApplicationRepository applicationRepository,
            ApplicationMaterialRepository materialRepository,
            ClaimService claimService) {
        // 本项目没有全局 Clock Bean（既有服务各自传入），此处与其他装配保持一致
        return new ClaimReviewService(reviewRepository, applicationRepository,
                materialRepository, claimService, Clock.systemUTC());
    }
}
