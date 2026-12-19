package com.jobpilot.config;

import java.time.Clock;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.jdbc.core.JdbcTemplate;

import com.jobpilot.ai.credential.AiCredentialRepository;
import com.jobpilot.ai.credential.InMemoryAiCredentialRepository;
import com.jobpilot.ai.credential.JdbcAiCredentialRepository;
import com.jobpilot.aitask.repository.AiTaskRepository;
import com.jobpilot.aitask.repository.InMemoryAiTaskRepository;
import com.jobpilot.aitask.repository.JdbcAiTaskRepository;
import com.jobpilot.approval.repository.ApprovalAuditRepository;
import com.jobpilot.approval.repository.ApprovalRepository;
import com.jobpilot.approval.repository.InMemoryApprovalRepository;
import com.jobpilot.approval.repository.JdbcApprovalAuditRepository;
import com.jobpilot.approval.repository.JdbcApprovalRepository;
import com.jobpilot.approval.service.ApprovalAuditLog;
import com.jobpilot.application.repository.ApplicationMaterialRepository;
import com.jobpilot.application.repository.ApplicationProgressAuditLog;
import com.jobpilot.application.repository.InMemoryApplicationProgressAuditLog;
import com.jobpilot.application.repository.JdbcApplicationMaterialRepository;
import com.jobpilot.application.repository.JdbcApplicationProgressAuditLog;
import com.jobpilot.application.service.ApplicationMaterialStore;

/**
 * 存储模式装配（E.7-E）：{@code app.persistence.mode=memory|jdbc}，两套实现<b>互斥</b>。
 *
 * <h2>互斥保证</h2>
 * <p>每个端口在每个模式下<b>只有一个</b>候选 Bean（另一模式的 Bean 根本不注册），
 * 因此不存在 {@code NoUniqueBeanDefinitionException}；也不存在"同时在跑两套存储"的
 * 半切换状态。模式与 Bean 的对应关系：
 *
 * <pre>
 *                          memory（默认）                      jdbc
 *  ApplicationMaterialRepository   ApplicationMaterialStore   JdbcApplicationMaterialRepository
 *  ApprovalRepository              InMemoryApprovalRepository JdbcApprovalRepository
 *  ApprovalAuditRepository         ApprovalAuditLog           JdbcApprovalAuditRepository
 * </pre>
 *
 * <h2>失败语义（不静默降级）</h2>
 * <ul>
 *   <li>未知模式：{@link PersistenceProperties#setMode} 绑定期抛异常 → 启动失败；</li>
 *   <li>{@code jdbc} 但缺 {@code JdbcTemplate}（即缺 DataSource）：Bean 依赖不满足 →
 *       启动失败，<b>不会</b>回退到内存实现；</li>
 *   <li>{@code memory} 模式下 JDBC 适配器<b>不注册</b>，不建立任何新连接。</li>
 * </ul>
 *
 * <h2>为什么单独一个配置类</h2>
 * <p>存储选择集中在一处，既便于用 {@code ApplicationContextRunner} 直接验证两种装配，
 * 也避免"材料 Bean 在 A 类、审批 Bean 在 B 类"导致漏改一半。业务服务仍由各自的
 * 配置类创建，只依赖端口接口。
 *
 * <h2>不在本类做的事</h2>
 * <ul>
 *   <li>不直接决定审批 API 的 {@code persistence/reliable} 字面量——由
 *       {@code ApprovalReliability} 按同一模式推导，避免两处口径漂移；</li>
 *   <li>不装配 {@code ClaimAuditLog}：该端口自 E.4-D 起就是 JDBC 实现（写
 *       {@code action_logs}），属既有设计，本阶段未改变其行为（见报告"已知边界"）。</li>
 * </ul>
 */
@Configuration
@EnableConfigurationProperties(PersistenceProperties.class)
public class PersistenceConfiguration {

    // ------------------------------------------------------------------
    // memory（默认；matchIfMissing=true 保证"未配置 = 内存"）
    // ------------------------------------------------------------------

    @Bean
    @ConditionalOnProperty(
            prefix = "app.persistence", name = "mode",
            havingValue = PersistenceProperties.MODE_MEMORY, matchIfMissing = true)
    public ApplicationMaterialRepository memoryApplicationMaterialRepository() {
        return new ApplicationMaterialStore(Clock.systemUTC());
    }

    @Bean
    @ConditionalOnProperty(
            prefix = "app.persistence", name = "mode",
            havingValue = PersistenceProperties.MODE_MEMORY, matchIfMissing = true)
    public ApprovalRepository memoryApprovalRepository() {
        return new InMemoryApprovalRepository();
    }

    @Bean
    @ConditionalOnProperty(
            prefix = "app.persistence", name = "mode",
            havingValue = PersistenceProperties.MODE_MEMORY, matchIfMissing = true)
    public ApprovalAuditRepository memoryApprovalAuditRepository() {
        return new ApprovalAuditLog(Clock.systemUTC());
    }

    /**
     * 申请进展审计（E.16）：{@code action_logs}、{@code entity_type='application'}，
     * 模式对齐审批审计（{@code entity_type='approval'}）。只追加；内存实现重启即丢失，
     * JDBC 实现由 {@code JdbcApplicationProgressAuditLog} 承载。
     */
    @Bean
    @ConditionalOnProperty(
            prefix = "app.persistence", name = "mode",
            havingValue = PersistenceProperties.MODE_MEMORY, matchIfMissing = true)
    public ApplicationProgressAuditLog memoryApplicationProgressAuditLog() {
        return new InMemoryApplicationProgressAuditLog();
    }

    /**
     * 异步任务（MVP #13）：内存实现重启丢失；生产/多实例请切 {@code jdbc}。
     */
    @Bean
    @ConditionalOnProperty(
            prefix = "app.persistence", name = "mode",
            havingValue = PersistenceProperties.MODE_MEMORY, matchIfMissing = true)
    public AiTaskRepository memoryAiTaskRepository() {
        return new InMemoryAiTaskRepository(Clock.systemUTC());
    }

    /** 用户模型密钥（E.24-A）：内存实现重启丢失，生产用 jdbc。 */
    @Bean
    @ConditionalOnProperty(
            prefix = "app.persistence", name = "mode",
            havingValue = PersistenceProperties.MODE_MEMORY, matchIfMissing = true)
    public AiCredentialRepository memoryAiCredentialRepository() {
        return new InMemoryAiCredentialRepository(Clock.systemUTC());
    }

    // ------------------------------------------------------------------
    // jdbc（需真实数据库；缺 JdbcTemplate 即启动失败）
    // ------------------------------------------------------------------

    /**
     * JDBC 组合实现：同一 {@link JdbcTemplate} 派生"版本 + 引用"两个委托，
     * 二者共享同一 {@code DataSource} 与事务管理器（构造层面的静态保证）。
     */
    @Bean
    @ConditionalOnProperty(
            prefix = "app.persistence", name = "mode",
            havingValue = PersistenceProperties.MODE_JDBC)
    public ApplicationMaterialRepository jdbcApplicationMaterialRepository(JdbcTemplate jdbcTemplate) {
        return new JdbcApplicationMaterialRepository(jdbcTemplate, Clock.systemUTC());
    }

    @Bean
    @ConditionalOnProperty(
            prefix = "app.persistence", name = "mode",
            havingValue = PersistenceProperties.MODE_JDBC)
    public ApprovalRepository jdbcApprovalRepository(JdbcTemplate jdbcTemplate) {
        return new JdbcApprovalRepository(jdbcTemplate, Clock.systemUTC());
    }

    @Bean
    @ConditionalOnProperty(
            prefix = "app.persistence", name = "mode",
            havingValue = PersistenceProperties.MODE_JDBC)
    public ApprovalAuditRepository jdbcApprovalAuditRepository(JdbcTemplate jdbcTemplate) {
        return new JdbcApprovalAuditRepository(jdbcTemplate, Clock.systemUTC());
    }

    /** 申请进展审计的 JDBC 实现（E.16；entity_type='application'，写 action_logs）。 */
    @Bean
    @ConditionalOnProperty(
            prefix = "app.persistence", name = "mode",
            havingValue = PersistenceProperties.MODE_JDBC)
    public ApplicationProgressAuditLog jdbcApplicationProgressAuditLog(JdbcTemplate jdbcTemplate) {
        return new JdbcApplicationProgressAuditLog(jdbcTemplate, Clock.systemUTC());
    }

    /** 异步任务（MVP #13）：{@code ai_tasks}（V21）持久化实现。 */
    @Bean
    @ConditionalOnProperty(
            prefix = "app.persistence", name = "mode",
            havingValue = PersistenceProperties.MODE_JDBC)
    public AiTaskRepository jdbcAiTaskRepository(JdbcTemplate jdbcTemplate) {
        return new JdbcAiTaskRepository(jdbcTemplate, Clock.systemUTC());
    }

    /** 用户模型密钥（E.24-A）：{@code user_ai_credentials}（V23）持久化实现。 */
    @Bean
    @ConditionalOnProperty(
            prefix = "app.persistence", name = "mode",
            havingValue = PersistenceProperties.MODE_JDBC)
    public AiCredentialRepository jdbcAiCredentialRepository(JdbcTemplate jdbcTemplate) {
        return new JdbcAiCredentialRepository(jdbcTemplate, Clock.systemUTC());
    }
}
