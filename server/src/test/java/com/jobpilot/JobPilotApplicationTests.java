package com.jobpilot;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.boot.test.context.SpringBootTest;

/**
 * 应用启动冒烟测试（{@code @SpringBootTest} 全上下文）。
 *
 * <h2>真实依赖（E.7-A 定位结论，必须如实理解）</h2>
 * <p>本测试**必须**有可连接的 MySQL 8.4.13+（UTC、utf8mb4）才能通过，原因不是测试写得不对，
 * 而是**应用的启动安全设计**：
 * <ol>
 *   <li>{@code spring.datasource.url} 默认指向 compose 服务名 {@code mysql}（本机不可解析）；</li>
 *   <li>{@link com.jobpilot.config.DatabaseVersionGuard} 是 {@code ApplicationRunner}，
 *       在测试上下文加载时执行 {@code SELECT VERSION()} 与 {@code SELECT @@session.time_zone}，
 *       连接失败即抛异常使上下文加载失败（fail-fast，ADR-003 §3/§5）；</li>
 *   <li>因此"上下文可加载"与"数据库版本/时区合规"在本应用中是**同一个事实**。</li>
 * </ol>
 *
 * <h2>为什么不 mock 数据源</h2>
 * <p>用替身 DataSource 返回伪造的 {@code 8.4.13} / {@code +00:00} 会把**真实的数据库版本检查
 * 变成静态假检查**（E.7-A 明确禁止），并且会让"启动门禁失效"这类真实缺陷永远测不出来。
 * 所以本测试保持原样，只做**显式环境门控**：
 *
 * <pre>
 * 有 MySQL 时：
 *   JOBPILOT_RUN_STARTUP_TEST=true ./mvnw test -Dtest=JobPilotApplicationTests
 * </pre>
 *
 * <p>默认构建**不执行**（显示为 skipped），状态记为 **NOT_RUN（需 MySQL）**，
 * 不计入 PASS——它不会掩盖任何事实，也不会被当作通过。无数据库条件下的
 * 模块装配由各 `@WebMvcTest` 切片测试覆盖；守卫的版本/时区判断逻辑由
 * {@code DatabaseVersionGuardTest}（14 例纯函数测试）覆盖。
 */
@SpringBootTest
@EnabledIfEnvironmentVariable(
        named = "JOBPILOT_RUN_STARTUP_TEST",
        matches = "true",
        disabledReason = "需要可连接的 MySQL 8.4.13+（UTC/utf8mb4）；设置 JOBPILOT_RUN_STARTUP_TEST=true 启用")
class JobPilotApplicationTests {

    @Test
    void contextLoads() {
        // 上下文加载成功即为通过（含 DatabaseVersionGuard 的真实版本与时区检查）
    }
}
