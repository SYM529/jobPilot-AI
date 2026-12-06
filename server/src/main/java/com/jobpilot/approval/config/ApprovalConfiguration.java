package com.jobpilot.approval.config;

import java.time.Clock;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import com.jobpilot.approval.repository.ApprovalAuditRepository;
import com.jobpilot.approval.repository.ApprovalRepository;
import com.jobpilot.approval.service.ApprovalService;
import com.jobpilot.application.repository.ApplicationRepository;
import com.jobpilot.application.repository.ApplicationVersionRepository;

/**
 * 审批模块装配（E.6-C）。
 *
 * <p><b>存储选择（E.7-E）</b>：审批仓储与审计的 Bean 已迁至
 * {@link com.jobpilot.config.PersistenceConfiguration}，由
 * {@code app.persistence.mode}（{@code memory} 默认 / {@code jdbc}）互斥装配；
 * 本类只负责服务与过滤器的创建，参数类型为端口接口，<b>无模式分支</b>。
 *
 * <p><b>可靠性状态随模式变化</b>：{@code memory} 标注 {@code in_memory / reliable=false}；
 * {@code jdbc}（已执行 V18 迁移并完成联调）标注 {@code database / reliable=true}。
 * 任何模式都不得宣称"批准 = 已投递"。
 */
@Configuration
public class ApprovalConfiguration {

    @Bean
    public ApprovalService approvalService(
            ApprovalRepository approvalRepository,
            ApprovalAuditRepository approvalAuditRepository,
            ApplicationRepository applicationRepository,
            ApplicationVersionRepository applicationVersionRepository,
            com.jobpilot.approval.service.ApprovalRejectAuditRecorder approvalRejectAuditRecorder) {
        // 注入的是 Spring 代理（@Component + @Transactional(REQUIRES_NEW)），
        // 保证拒绝审计在独立事务中提交，不随外层审批事务回滚（E.7-F-E 修复 F-3）
        return new ApprovalService(approvalRepository, approvalAuditRepository,
                applicationRepository, applicationVersionRepository, Clock.systemUTC(),
                approvalRejectAuditRecorder);
    }

    /**
     * 审批路径可靠性标注头（E.6-C1）。
     *
     * <p>注册为最高优先级的 Servlet Filter：先于认证/安全过滤器设置响应头，
     * 保证 401/403 与全局异常处理器生成的错误响应同样携带标注
     * （内存模式 {@code in_memory / false}；JDBC 模式 {@code database / true}）。
     * URL 覆盖 {@code /api/v1/*} 后由过滤器内部仅对审批路径设头，其余放行——
     * 不改任何其他模块的响应契约。
     */
    @Bean
    public org.springframework.boot.web.servlet.FilterRegistrationBean<
            com.jobpilot.approval.web.ApprovalReliabilityHeaderFilter>
            approvalReliabilityHeaderFilter(
                    com.jobpilot.config.PersistenceProperties persistenceProperties) {
        var registration = new org.springframework.boot.web.servlet.FilterRegistrationBean<>(
                new com.jobpilot.approval.web.ApprovalReliabilityHeaderFilter(
                        persistenceProperties.isJdbc()));
        registration.addUrlPatterns("/api/v1/*");
        registration.setOrder(org.springframework.core.Ordered.HIGHEST_PRECEDENCE);
        registration.setName("approvalReliabilityHeaderFilter");
        return registration;
    }
}
