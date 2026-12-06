package com.jobpilot.config;

import static org.assertj.core.api.Assertions.assertThat;

import java.lang.reflect.Constructor;
import java.util.Arrays;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

import com.jobpilot.approval.repository.ApprovalAuditRepository;
import com.jobpilot.approval.repository.ApprovalRepository;
import com.jobpilot.approval.repository.InMemoryApprovalRepository;
import com.jobpilot.approval.repository.JdbcApprovalAuditRepository;
import com.jobpilot.approval.repository.JdbcApprovalRepository;
import com.jobpilot.approval.service.ApprovalAuditLog;
import com.jobpilot.approval.service.ApprovalService;
import com.jobpilot.application.repository.ApplicationMaterialRepository;
import com.jobpilot.application.repository.JdbcApplicationMaterialRepository;
import com.jobpilot.application.service.ApplicationMaterialStore;
import com.jobpilot.application.service.ApplicationService;
import com.jobpilot.application.service.MaterialGenerationService;

/**
 * E.7-E 装配测试：{@code app.persistence.mode} 的两种模式<b>互斥</b>且失败显式。
 *
 * <p>只加载 {@link PersistenceConfiguration}（不启动 Spring Boot、不连数据库）：
 * {@code jdbc} 分支注入一个<b>不会建立连接</b>的 {@link JdbcTemplate}
 * （{@link DriverManagerDataSource} 仅在真正取连接时才连），因此本测试不产生任何网络/DB 行为。
 *
 * <p>本类证明的是"注册了哪些 Bean"与"缺依赖时是否失败"，<b>不</b>证明 SQL 可执行、
 * 事务可回滚、跨实例并发安全——那些需要真实 MySQL（BLOCKED）。
 */
class PersistenceModeWiringTest {

    private final ApplicationContextRunner runner = new ApplicationContextRunner()
            .withUserConfiguration(PersistenceConfiguration.class);

    /** 惰性数据源：构造 JdbcTemplate 不触发连接。 */
    private static JdbcTemplate offlineJdbcTemplate() {
        return new JdbcTemplate(new DriverManagerDataSource(
                "jdbc:mysql://127.0.0.1:3306/jobpilot_unused"));
    }

    @Test
    @DisplayName("未配置模式 → 默认 memory：三个端口都只有内存实现，且不存在 JDBC 适配器")
    void defaultModeWiresMemoryOnly() {
        runner.run(context -> {
            assertThat(context).hasNotFailed();

            assertThat(context).hasSingleBean(ApplicationMaterialRepository.class);
            assertThat(context.getBean(ApplicationMaterialRepository.class))
                    .isInstanceOf(ApplicationMaterialStore.class);

            assertThat(context).hasSingleBean(ApprovalRepository.class);
            assertThat(context.getBean(ApprovalRepository.class))
                    .isInstanceOf(InMemoryApprovalRepository.class);

            assertThat(context).hasSingleBean(ApprovalAuditRepository.class);
            assertThat(context.getBean(ApprovalAuditRepository.class))
                    .isInstanceOf(ApprovalAuditLog.class);

            // 反向：JDBC 实现不应被注册（不是"注册了但没用到"）
            assertThat(context).doesNotHaveBean(JdbcApplicationMaterialRepository.class);
            assertThat(context).doesNotHaveBean(JdbcApprovalRepository.class);
            assertThat(context).doesNotHaveBean(JdbcApprovalAuditRepository.class);
        });
    }

    @Test
    @DisplayName("显式 memory → 与默认一致（不存在重复候选 Bean）")
    void explicitMemoryModeWiresMemoryOnly() {
        runner.withPropertyValues("app.persistence.mode=memory").run(context -> {
            assertThat(context).hasNotFailed();
            assertThat(context).hasSingleBean(ApplicationMaterialRepository.class);
            assertThat(context).hasSingleBean(ApprovalRepository.class);
            assertThat(context).hasSingleBean(ApprovalAuditRepository.class);
            assertThat(context.getBean(ApprovalRepository.class))
                    .isInstanceOf(InMemoryApprovalRepository.class);
        });
    }

    @Test
    @DisplayName("jdbc 模式 → 三个端口都只有 JDBC 实现，且不存在内存实现")
    void jdbcModeWiresJdbcOnly() {
        runner.withPropertyValues("app.persistence.mode=jdbc")
                .withBean("jdbcTemplate", JdbcTemplate.class, PersistenceModeWiringTest::offlineJdbcTemplate)
                .run(context -> {
                    assertThat(context).hasNotFailed();

                    assertThat(context).hasSingleBean(ApplicationMaterialRepository.class);
                    assertThat(context.getBean(ApplicationMaterialRepository.class))
                            .isInstanceOf(JdbcApplicationMaterialRepository.class);

                    assertThat(context).hasSingleBean(ApprovalRepository.class);
                    assertThat(context.getBean(ApprovalRepository.class))
                            .isInstanceOf(JdbcApprovalRepository.class);

                    assertThat(context).hasSingleBean(ApprovalAuditRepository.class);
                    assertThat(context.getBean(ApprovalAuditRepository.class))
                            .isInstanceOf(JdbcApprovalAuditRepository.class);

                    // 反向：内存实现不应被注册（不存在的"半切换"状态）
                    assertThat(context).doesNotHaveBean(ApplicationMaterialStore.class);
                    assertThat(context).doesNotHaveBean(InMemoryApprovalRepository.class);
                    assertThat(context).doesNotHaveBean(ApprovalAuditLog.class);
                    // 单一 JdbcTemplate：审批与审计共用同一数据源的前提
                    assertThat(context).hasSingleBean(JdbcTemplate.class);
                });
    }

    @Test
    @DisplayName("非法模式 → 启动失败（不静默回退 memory）")
    void invalidModeFailsFast() {
        runner.withPropertyValues("app.persistence.mode=mysql").run(context -> {
            assertThat(context).hasFailed();
            assertThat(context.getStartupFailure())
                    .hasRootCauseInstanceOf(IllegalArgumentException.class);
            assertThat(rootCauseMessage(context.getStartupFailure()))
                    .contains("app.persistence.mode")
                    .contains("memory")
                    .contains("jdbc");
        });
    }

    @Test
    @DisplayName("jdbc 模式缺 JdbcTemplate → 启动失败（不回退内存实现）")
    void jdbcModeWithoutJdbcTemplateFails() {
        runner.withPropertyValues("app.persistence.mode=jdbc").run(context -> {
            assertThat(context).hasFailed();
            // 失败原因必须指向缺失的 JdbcTemplate（说明没有走内存实现这条路）
            assertThat(rootCauseMessage(context.getStartupFailure())).contains("JdbcTemplate");
            assertThat(context.getStartupFailure())
                    .hasRootCauseInstanceOf(org.springframework.beans.factory.NoSuchBeanDefinitionException.class);
        });
    }

    @Test
    @DisplayName("三个业务服务只依赖端口接口，不依赖任何具体实现类")
    void servicesDependOnPortsOnly() {
        assertConstructorUsesOnlyPorts(ApplicationService.class);
        assertConstructorUsesOnlyPorts(MaterialGenerationService.class);
        assertConstructorUsesOnlyPorts(ApprovalService.class);
    }

    private static void assertConstructorUsesOnlyPorts(Class<?> type) {
        Constructor<?>[] constructors = type.getConstructors();
        assertThat(constructors).as(type.getSimpleName() + " 应有公开构造器").isNotEmpty();
        for (Constructor<?> constructor : constructors) {
            assertThat(Arrays.stream(constructor.getParameterTypes()).map(Class::getName).toList())
                    .as(type.getSimpleName() + " 不得直接依赖具体存储实现")
                    .noneMatch(name -> name.endsWith("ApplicationMaterialStore")
                            || name.endsWith("InMemoryApprovalRepository")
                            || name.endsWith("JdbcApplicationMaterialRepository")
                            || name.endsWith("JdbcApprovalRepository")
                            || name.endsWith("JdbcApprovalAuditRepository"));
        }
    }

    private static String rootCauseMessage(Throwable failure) {
        Throwable cursor = failure;
        while (cursor.getCause() != null) {
            cursor = cursor.getCause();
        }
        return cursor.getMessage() == null ? failure.toString() : cursor.getMessage();
    }
}
