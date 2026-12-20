package com.jobpilot.application.repository;

import java.util.List;
import java.util.Optional;

import com.jobpilot.application.domain.Application;
import com.jobpilot.application.domain.ApplicationEnums;
import com.jobpilot.application.domain.ApplicationStatus;

/**
 * 申请仓储（对应 {@code applications} 表 / ddl-spec §3.12，E.6-A）。
 *
 * <p><b>隔离</b>：所有查询带 userId，跨用户在接口层不可达（统一 404）。
 * <b>不可覆盖</b>：没有 update 业务字段的通道（状态推进属 E.6-B 审批闭环，
 * 本阶段不提供）；软删除由 {@link #softDelete} 表达。
 */
public interface ApplicationRepository {

    /** 写入申请（created_at/updated_at 由数据库时钟生成）。 */
    Application insert(NewApplication application);

    /** 按主键 + 用户查询（不含已软删除）。 */
    Optional<Application> findByIdAndUserId(long id, long userId);

    /** 同用户同岗位的申请（UQ(user_id, job_id) 前置检查；唯一键是并发最终保障）。 */
    Optional<Application> findByUserIdAndJobId(long userId, long jobId);

    /**
     * 为尚未绑定简历版本的申请补写绑定（E.11：by-job 幂等入口可补绑）。
     *
     * <p><b>条件更新</b>：仅当 {@code resume_version_id IS NULL} 且未软删除时写入；
     * 已绑定（无论是否同一版本）一律不覆盖，返回 0。并发下先到者生效，
     * 后到者由调用方回读已有绑定（不报错、不覆盖）。
     *
     * @return 受影响行数（1 = 已补写；0 = 已绑定 / 已删除 / 不存在）
     */
    int bindResumeVersionIfUnbound(long userId, long applicationId, long resumeVersionId);

    /** 分页查询当前用户申请（可按状态过滤；默认按 id 倒序）。 */
    Page findByUserId(long userId, Query query);

    /** 软删除。返回受影响行数。 */
    int softDelete(long userId, long id);

    /**
     * 用户报告已投递（E.16 / E16-4；设计 phase-d-database-design.md L387 逐字规则）。
     *
     * <p><b>写入范围（冻结设计原文："仅写 completion_source=user_reported + note"）</b>：
     * {@code applied_at}（用户自述的投递时间）+ {@code completion_source='user_reported'}
     * + {@code completion_note}。<b>不改变 {@code status}</b>——申请进度状态与投递记录
     * 是两个维度（E16-3 四状态区分），用户自述不触发任何状态机。
     *
     * <p><b>条件更新（并发与终态保护）</b>：{@code WHERE} 带
     * {@code user_id + id + deleted_at IS NULL + applied_at IS NULL
     * + status IN (四值非终态白名单)}。返回 0 表示"已终态 / 已记录投递 / 并发被改"，
     * 调用方据此拒绝（复用既有 42201），不得覆盖用户先前的投递记录。
     *
     * <p><b>调用约束</b>：与版本写入同锁协议——调用方必须在同一事务内先取
     * {@link #lockByIdAndUserId} 父行锁。
     *
     * @return 受影响行数（1 = 成功；0 = 条件不满足）
     */
    int markAppliedByUser(long userId, long applicationId, java.time.Instant appliedAt,
            String completionNote);

    /**
     * 用户回填终态（E.16 / E16-4；设计 §5.1 状态表"谁写入"：completed/failed
     * 为"用户回填"，withdrawn 为独立终态、撤销需二次确认 + 审计）。
     *
     * <p><b>目标状态白名单</b>：仅 {@code completed / failed / withdrawn} 三值
     * （由服务层保证，仓储层 {@code WHERE} 再挡一层）——不新增任何状态枚举；
     * {@code reviewed / approved / user_action_required} 的写入者不是本方法
     * （reviewed/approved 属用户检查/审批语义，user_action_required 属批准自动流转，
     * 均未在本阶段接线，登记缺口）。
     *
     * <p><b>列语义（忠于冻结设计）</b>：{@code completed} 额外写
     * {@code completion_source}（服务层固定传 {@code user_reported}）+ {@code completion_note}；
     * {@code failed} 写 {@code failure_reason}（"failed 记 failure_reason"，设计原文）；
     * {@code withdrawn} 备注 {@code completion_note}，不写 completion_source
     * （状态表仅 completed 标注"区分 completion_source"）。
     *
     * <p><b>条件更新</b>：{@code WHERE} 带 {@code status IN (四值非终态白名单)}；
     * 返回 0 = 已终态 / 并发被改，调用方拒绝（复用 42201）。
     *
     * @return 受影响行数（1 = 成功；0 = 条件不满足）
     */
    int reportTerminalOutcomeByUser(long userId, long applicationId,
            com.jobpilot.application.domain.ApplicationStatus outcome,
            com.jobpilot.application.domain.ApplicationEnums.CompletionSource completionSource,
            String completionNote, String failureReason);

    /**
     * 取申请父行排他锁（E.10-C / N-7 统一版本读写锁协议）。
     *
     * <p><b>协议</b>：任何会改变 {@code application_versions} 版本水位的操作，
     * 都必须在<b>同一事务</b>内先调用本方法，再读取水位、校验上限、写入版本，直到事务结束。
     * 锁顺序固定为 {@code applications → approvals → application_versions}，
     * 与审批路径（{@code ApprovalService.approve/consume} 的
     * {@code lockApplicationForApproval}）保持一致，不得出现反向顺序。
     *
     * <p><b>为什么锁父行而不依赖版本表的间隙锁</b>：所有写者都在<b>同一个</b>父行上排队，
     * 互斥由"共同锁对象"提供，与优化器最终选择哪个索引、锁多少间隙无关；
     * 若靠 {@code SELECT ... FOR UPDATE} 在 {@code application_versions} 上的间隙锁，
     * 其覆盖范围取决于执行计划（如 {@code ORDER BY ... LIMIT 1} 可能只锁记录不锁后继间隙），
     * 不能作为上限正确性的唯一依据。
     *
     * <p><b>实现约束（不得退化）</b>：
     * <ul>
     *   <li>JDBC 实现必须执行真实的
     *       {@code SELECT ... FROM applications WHERE user_id = ? AND id = ? FOR UPDATE}；</li>
     *   <li><b>不得</b>用 JVM {@code synchronized} 代替数据库锁（多实例下无效）；</li>
     *   <li>本方法在事务外调用无意义（语句级锁立即释放），调用方必须处于事务内；</li>
     *   <li>行不存在时静默返回（不抛 404）——归属校验由调用方先行完成，
     *       避免锁方法承担业务语义。</li>
     * </ul>
     *
     * <p><b>该方法为抽象方法（非 default）</b>：若给默认空实现，未来的 JDBC 变体
     * 可能忘记覆盖而<b>静默退化为无锁</b>，这类缺陷不会在测试里暴露。代价是
     * 内存替身必须显式实现（语义为 no-op，见其 javadoc）。
     */
    void lockByIdAndUserId(long userId, long applicationId);

    /** 新建内容（status 初始为 drafted；source 初始为 manual）。 */
    record NewApplication(
            long userId,
            long jobId,
            Long resumeVersionId,
            ApplicationStatus status,
            ApplicationEnums.Source source,
            String notes) {
    }

    /** 查询条件。 */
    record Query(ApplicationStatus status, int page, int pageSize) {
    }

    /** 分页结果。 */
    record Page(List<Application> items, long total) {
    }
}
