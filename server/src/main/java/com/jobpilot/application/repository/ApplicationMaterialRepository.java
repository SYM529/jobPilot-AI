package com.jobpilot.application.repository;

/**
 * 材料仓储的组合端口（E.7-D1：接线准备的依赖收敛点）。
 *
 * <p><b>为什么需要这个空接口</b>：版本与引用在业务上共用同一存储边界
 * （"版本 + 其引用快照"必须一起被读、一起被补偿删除），实现也只有一个
 * （内存 Store 或未来的 JDBC 组合）。若服务层分别声明两个字段，注入同一 Bean 两次
 * 在语义上没错，但会让"它们其实是一份存储"这一事实在类型上消失。
 * 组合端口把这句话写进类型系统：{@code ApplicationMaterialRepository}
 * = 版本 + 引用，同一个实现、同一份事务边界。
 *
 * <p>实现：{@code app.persistence.mode=memory} 时为 {@code ApplicationMaterialStore}；
 * {@code jdbc} 时为 {@code JdbcApplicationVersionRepository} +
 * {@code JdbcGenerationClaimRefRepository} 的适配器组合（V16/V17，重启保留）。
 *
 * <p>本接口<b>不新增任何方法</b>，只做类型组合；不改变任何业务语义。
 */
public interface ApplicationMaterialRepository
        extends ApplicationVersionRepository, GenerationClaimRefRepository {
}
