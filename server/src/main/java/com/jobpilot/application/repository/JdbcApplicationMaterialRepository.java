package com.jobpilot.application.repository;

import java.time.Clock;
import java.util.List;
import java.util.Objects;
import java.util.Optional;

import org.springframework.jdbc.core.JdbcTemplate;

import com.jobpilot.application.domain.ApplicationVersion;
import com.jobpilot.application.domain.ApplicationVersionCause;
import com.jobpilot.application.domain.ApplicationVersionKind;
import com.jobpilot.application.domain.GenerationClaimRef;

/**
 * {@link ApplicationMaterialRepository} 的 JDBC 组合实现（E.7-D1，{@code app.persistence.mode=jdbc} 时装配）。
 *
 * <p><b>存在理由</b>：服务层依赖的是"版本 + 引用"的组合端口
 * （{@link ApplicationMaterialRepository}），而 JDBC 侧拆成两个适配器。
 * 本类把两者组合为同一端口。
 *
 * <p><b>同一数据源</b>：两个委托对象由<b>同一个</b> {@link JdbcTemplate} 构造，
 * 因此它们共享同一 {@code DataSource} 与事务管理器；服务层的一个
 * {@code @Transactional} 方法内，"建版本 + 写引用 + 失败删版本"处于同一物理事务。
 * 真实提交/回滚行为由 {@code MaterialGenerationJdbcIntegrationTest} 覆盖。
 *
 * <p><b>无 Spring 类级注解</b>：Bean 由 {@code PersistenceConfiguration} 在
 * {@code app.persistence.mode=jdbc} 时显式声明（不加 {@code @Component} 是为了让
 * "哪个模式注册哪个实现"只有一个决定点）。
 *
 * <h2>事务边界（重要）</h2>
 * <p>两个委托对象是<b>本类内部 new 出来的普通对象，不是 Spring Bean</b>——
 * 它们方法上的 {@code @Transactional} <b>不会被代理</b>。因此多语句操作的
 * 事务边界必须由<b>本类</b>声明：
 * <ul>
 *   <li>{@link #save}（COUNT + 多条 INSERT）—— {@code @Transactional}；</li>
 *   <li>{@link #removeVersion}（先删引用、再删版本）—— {@code @Transactional}；</li>
 *   <li>{@code appendVersion}/{@code find*}：单语句，由调用方事务或自动提交承担。</li>
 * </ul>
 * 若将来把委托改成注入的 Bean，务必同步复核此处，避免"双事务"或"无事务"。
 */
public class JdbcApplicationMaterialRepository implements ApplicationMaterialRepository {

    private final JdbcApplicationVersionRepository versions;

    private final JdbcGenerationClaimRefRepository refs;

    /** 生产用构造：同一 JdbcTemplate 派生两个委托（共享数据源与事务）。 */
    public JdbcApplicationMaterialRepository(JdbcTemplate jdbc, Clock clock) {
        Objects.requireNonNull(jdbc, "jdbc 不能为 null");
        this.versions = new JdbcApplicationVersionRepository(jdbc, clock);
        this.refs = new JdbcGenerationClaimRefRepository(jdbc, clock);
    }

    /** 测试/替换用构造：显式指定两个委托（必须同源，调用方自行保证）。 */
    public JdbcApplicationMaterialRepository(
            JdbcApplicationVersionRepository versions,
            JdbcGenerationClaimRefRepository refs) {
        this.versions = Objects.requireNonNull(versions, "versions 不能为 null");
        this.refs = Objects.requireNonNull(refs, "refs 不能为 null");
    }

    @Override
    public ApplicationVersion appendVersion(
            long userId, long applicationId, ApplicationVersionKind kind,
            String content, ApplicationVersionCause cause, String generator) {
        return versions.appendVersion(userId, applicationId, kind, content, cause, generator);
    }

    @Override
    public List<ApplicationVersion> findVersions(long userId, long applicationId) {
        return versions.findVersions(userId, applicationId);
    }

    @Override
    public ApplicationVersion findVersion(long userId, long applicationId, long versionId) {
        return versions.findVersion(userId, applicationId, versionId);
    }

    @Override
    public Optional<ApplicationVersion> findCurrent(
            long userId, long applicationId, ApplicationVersionKind kind) {
        return versions.findCurrent(userId, applicationId, kind);
    }

    /** 透传"当前版本的当前读"（E.10-C / N-1、N-2）；锁语义由 {@link JdbcApplicationVersionRepository} 承担。 */
    @Override
    public Optional<ApplicationVersion> findCurrentForUpdate(
            long userId, long applicationId, ApplicationVersionKind kind) {
        return versions.findCurrentForUpdate(userId, applicationId, kind);
    }

    @Override
    @org.springframework.transaction.annotation.Transactional(rollbackFor = Exception.class)
    public void removeVersion(long userId, long applicationId, long versionId) {
        versions.removeVersion(userId, applicationId, versionId);
    }

    @Override
    @org.springframework.transaction.annotation.Transactional(rollbackFor = Exception.class)
    public List<GenerationClaimRef> save(
            long userId, long applicationVersionId, List<NewRef> newRefs) {
        return refs.save(userId, applicationVersionId, newRefs);
    }

    @Override
    public List<GenerationClaimRef> findRefs(long userId, long applicationVersionId) {
        return refs.findRefs(userId, applicationVersionId);
    }
}
