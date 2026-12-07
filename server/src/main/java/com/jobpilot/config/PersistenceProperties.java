package com.jobpilot.config;

import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * 存储模式配置（E.7-E）。
 *
 * <p>前缀 {@code app.persistence}（沿用本项目 {@code app.*} 约定；任务书建议的
 * {@code jobpilot.persistence.*} 语义等价，改名会与既有 {@code app.auth}/{@code app.match}/
 * {@code app.generation} 分裂，故统一为 {@code app.*}）。
 *
 * <p>{@code mode} 严格二选一：
 * <ul>
 *   <li>{@code memory}（<b>默认</b>，未配置时即此值）：材料版本/引用/审批/审批审计
 *       全部走进程内存实现——<b>重启丢失、单实例</b>，审批标注
 *       {@code persistence=in_memory} / {@code reliable=false}；</li>
 *   <li>{@code jdbc}：走 {@code V16}–{@code V22} 对应的 JDBC 适配器
 *       （<b>需要已执行迁移的真实数据库</b>），审批标注
 *       {@code persistence=database} / {@code reliable=true}。</li>
 * </ul>
 *
 * <p><b>非法值在绑定阶段抛异常（启动失败）</b>，与 {@code app.generation.generator}
 * 同一口径：不认识的模式若被悄悄当作 memory，会让"以为已切库"的部署继续写内存，
 * 属于语义降级，必须显式失败。{@code jdbc} 模式缺少 {@code JdbcTemplate}/{@code DataSource}
 * 时同样启动失败（Bean 依赖缺失），不静默回退。
 *
 * <p><b>切换语义</b>：{@code mode=jdbc} 时，材料版本/引用/审批/审批审计/ai_tasks
 * 均落库；审批 API 的可靠性标注随之变为 {@code database / reliable=true}。
 * 任何模式下都不得宣称"批准 = 已投递"。
 */
@ConfigurationProperties(prefix = "app.persistence")
public class PersistenceProperties {

    /** 内存模式（默认）：非持久化，重启丢失。 */
    public static final String MODE_MEMORY = "memory";

    /** JDBC 模式：需要已执行 V16–V22 迁移的真实数据库。 */
    public static final String MODE_JDBC = "jdbc";

    private String mode = MODE_MEMORY;

    public String getMode() {
        return mode;
    }

    public void setMode(String mode) {
        String value = mode == null ? MODE_MEMORY : mode.strip();
        if (!MODE_MEMORY.equals(value) && !MODE_JDBC.equals(value)) {
            throw new IllegalArgumentException(
                    "app.persistence.mode 只允许 '" + MODE_MEMORY + "' 或 '" + MODE_JDBC
                            + "'，实际为 '" + mode + "'（不提供其它取值，也不静默回退）");
        }
        this.mode = value;
    }

    /** 是否 JDBC 模式（便于日志/诊断，不参与装配决策——装配由 {@code @ConditionalOnProperty} 决定）。 */
    public boolean isJdbc() {
        return MODE_JDBC.equals(mode);
    }
}
