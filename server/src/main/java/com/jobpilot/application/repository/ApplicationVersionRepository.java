package com.jobpilot.application.repository;

import java.util.List;
import java.util.Optional;

import com.jobpilot.application.domain.ApplicationVersion;
import com.jobpilot.application.domain.ApplicationVersionCause;
import com.jobpilot.application.domain.ApplicationVersionKind;

/**
 * 材料版本仓储端口（E.7-D；对应表 {@code application_versions} / V16）。
 *
 * <h2>契约</h2>
 * <ul>
 *   <li><b>租户隔离是方法参数的一部分</b>：每个方法都以 {@code userId} 作为
 *       强制条件，不存在"只按 applicationId / versionId 读写"的入口——
 *       跨用户访问在接口层不可表达；</li>
 *   <li><b>追加式</b>：{@link #append} 只新增，不提供任何"改正文/改哈希"的方法，
 *       历史版本不可变是接口层面的约束，而非某个实现的自觉；</li>
 *   <li><b>versionNo 按 (applicationId, kind) 独立递增</b>，唯一性由数据库
 *       {@code UQ(application_id, kind, version_no)} 兜底（内存实现用同步块等价）；</li>
 *   <li>{@link #removeVersion} 仅供"生成失败补偿"这一内部场景精确撤销
 *       <b>本次刚创建</b>的版本，不是公开业务语义。</li>
 * </ul>
 *
 * <h2>实现</h2>
 * <ul>
 *   <li>{@code ApplicationMaterialStore}（内存）：{@code app.persistence.mode=memory} 时装配，
 *       重启丢失、<b>非持久化</b>；</li>
 *   <li>{@link JdbcApplicationVersionRepository}（JDBC）：{@code jdbc} 模式装配，
 *       落 {@code application_versions}（V16），重启后保留。</li>
 * </ul>
 */
public interface ApplicationVersionRepository {

    /**
     * 每个 {@code (application, kind)} 允许保留的材料版本上限（E.10-C / N-8、N-9）。
     *
     * <p>口径：<b>每个申请 × 每种材料类型各 50 个</b>（不是"每个申请 50 个"）。
     * memory 与 JDBC 两种实现共用此常量，避免两套上限漂移。
     * 达到上限后<b>拒绝新增</b>（42211 {@code APPLICATION_VERSION_LIMIT_REACHED}），
     * 不删除、不覆盖、不静默裁剪任何历史版本。
     */
    int MAX_VERSIONS_PER_KIND = 50;

    /**
     * 追加新版本（不可变历史；versionNo 由实现按 kind 递增分配）。
     *
     * <p><b>调用约束（E.10-C / N-7）</b>：对既有申请的写入，调用方必须在<b>同一事务</b>内
     * 先取得 {@code applications} 父行排他锁
     * （{@code ApplicationRepository#lockByIdAndUserId}）再调用本方法，锁覆盖
     * "读水位 → 判上限 → 分配 versionNo → INSERT"全过程。实现层仍会做必要的
     * 上限校验与并发兜底，但<b>互斥性由调用方的父行锁提供</b>。
     *
     * @param cause     业务动作（create / user_edit / refine / regenerate）
     * @param generator 实现来源标识（不得等于 cause 取值）
     * @throws com.jobpilot.common.exception.BusinessException 达到版本上限时 42211
     */
    ApplicationVersion appendVersion(
            long userId, long applicationId, ApplicationVersionKind kind,
            String content, ApplicationVersionCause cause, String generator);

    /** 某申请的全部版本（新→旧）。 */
    List<ApplicationVersion> findVersions(long userId, long applicationId);

    /** 按版本主键读取（必须同时匹配 userId 与 applicationId；不存在抛 40410）。 */
    ApplicationVersion findVersion(long userId, long applicationId, long versionId);

    /** 某申请某 kind 的当前版本（最大 versionNo；无则 empty）。 */
    Optional<ApplicationVersion> findCurrent(
            long userId, long applicationId, ApplicationVersionKind kind);

    /**
     * 同 {@link #findCurrent}，但为<b>当前读</b>（E.10-C / N-1、N-2）。
     *
     * <p><b>为什么需要它</b>：MySQL 默认 REPEATABLE READ 下普通 {@code SELECT} 读事务快照。
     * 审批（approve）与消费（consume）都要判"目标版本是否已被更新版本取代"——
     * 若这一步用普通读，并发编辑在快照建立之后提交时判断会看到旧水位，
     * 从而放行一个已经过时的审批（与 E.7-F-D 批准的根因同类）。
     *
     * <p><b>顺带获得的串行化</b>：JDBC 实现是
     * {@code ... WHERE user_id=? AND application_id=? AND kind=? ORDER BY version_no DESC LIMIT 1 FOR UPDATE}，
     * 在 {@code uk_appver_app_kind_no} 上取记录锁 + 间隙锁；并发 {@code INSERT}
     * 更高 version_no 的事务会被阻塞到本事务结束，因此"判定当前版本"与"该判定仍然成立"
     * 在同一事务内不被插入破坏。
     *
     * <p><b>锁顺序</b>：调用方必须已经持有 {@code applications} 父行锁
     * （{@code lockApplicationForApproval}），保证 applications → application_versions
     * 的固定顺序；编辑路径只取版本间隙锁、不取父行锁，因此不存在反向等待。
     *
     * <p>默认实现退化为 {@link #findCurrent}——内存实现无快照概念，
     * {@code synchronized} 已保证读到最新状态；只有 JDBC 实现覆盖为 {@code FOR UPDATE}。
     */
    default Optional<ApplicationVersion> findCurrentForUpdate(
            long userId, long applicationId, ApplicationVersionKind kind) {
        return findCurrent(userId, applicationId, kind);
    }

    /** 精确移除指定版本（生成失败补偿的内部能力；不存在/不属于该用户时静默返回）。 */
    void removeVersion(long userId, long applicationId, long versionId);
}
