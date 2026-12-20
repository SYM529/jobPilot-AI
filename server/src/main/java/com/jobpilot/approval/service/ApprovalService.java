package com.jobpilot.approval.service;

import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.Objects;
import java.util.Optional;

import org.springframework.transaction.annotation.Transactional;

import com.jobpilot.approval.domain.Approval;
import com.jobpilot.approval.domain.ApprovalStatus;
import com.jobpilot.approval.repository.ApprovalAuditRepository;
import com.jobpilot.approval.repository.ApprovalRepository;
import com.jobpilot.application.domain.Application;
import com.jobpilot.application.domain.ApplicationVersion;
import com.jobpilot.application.repository.ApplicationRepository;
import com.jobpilot.application.repository.ApplicationVersionRepository;
import com.jobpilot.common.api.ApiErrorCode;
import com.jobpilot.common.exception.BusinessException;

/**
 * 人工审批服务（E.6-C）。
 *
 * <h2>业务不变量（全部 fail-closed）</h2>
 * <ol>
 *   <li><b>只能由用户本人批准</b>：批准人 = 当前认证用户；跨用户一律 40411/40409
 *       （不泄露存在性）。系统/AI 无任何自动批准入口；</li>
 *   <li><b>绑定确切版本与哈希</b>：审批记录 {applicationVersionId, contentHash,
 *       contentType, versionNo} 全部取<b>服务端保存的版本</b>，不接受客户端提供的哈希；</li>
 *   <li><b>单次消费</b>：消费是 CAS（仅 APPROVED → CONSUMED），重复消费 40910；</li>
 *   <li><b>过期 / 哈希 / 版本不一致拒绝</b>：42209 / 42208；</li>
 *   <li><b>被更新版本取代拒绝</b>：申请在该材料类型下已有更新版本时，旧审批消费 42210；
 *       <b>且不能再对旧版本创建审批</b>（E.10-C / N-1：复用 42210 拒绝，不新建、不作废现有 APPROVED）；</li>
 *   <li><b>审批 ≠ 执行</b>：消费只翻转审批状态并留痕，<b>不改</b> application 生命周期字段、
 *       不触发任何投递/发送（本系统无该能力）。</li>
 * </ol>
 *
 * <h2>新批准取代旧批准</h2>
 * 同一申请同一材料类型下，用户批准新版本时，旧的 APPROVED 记录自动置 VOIDED
 * 并记审计（{@code approval_void}，reason={@code superseded_by_new_approval}）——
 * 避免并存多条"有效批准"造成执行歧义。
 *
 * <h2>持久化状态（如实声明）</h2>
 * 由 {@code app.persistence.mode} 决定：{@code memory} 时审批与审计为内存承载
 * （重启丢失、单实例，{@code persistence=in_memory/reliable=false}）；
 * {@code jdbc} 时写入 {@code approvals}/{@code action_logs}（重启保留，
 * {@code persistence=database/reliable=true}）。任何模式下批准都≠已投递。
 */
public class ApprovalService {

    private final ApprovalRepository approvals;

    private final ApprovalAuditRepository auditLog;

    /** 拒绝审计的独立事务写入器（E.7-F-E 修复 F-3；必须为 Spring 代理对象）。 */
    private final ApprovalRejectAuditRecorder rejectAudit;

    private final ApplicationRepository applications;

    private final ApplicationVersionRepository versions;

    private final Clock clock;

    /**
     * 批准流程的进程内互斥锁（E.6-C1）。
     *
     * <p>锁对象独立于实例数据：只保护"幂等检查 → 作废旧批准 → 插入新批准"这一组
     * 非原子步骤，使同一申请同一材料类型在并发批准后**至多一条 APPROVED**。
     * <b>仅当前 JVM 有效</b>，多实例下不成立（如实声明，不冒充跨实例安全）。
     */
    private final Object approveLock = new Object();

    /**
     * 生产装配：拒绝审计走独立事务（{@code REQUIRES_NEW}，E.7-F-E）。
     *
     * <p>{@code rejectAudit} 必须是 Spring 注入的代理对象——若传入裸实例，
     * {@code @Transactional(REQUIRES_NEW)} 不会生效，拒绝审计仍会随外层回滚。
     */
    public ApprovalService(
            ApprovalRepository approvals,
            ApprovalAuditRepository auditLog,
            ApplicationRepository applications,
            ApplicationVersionRepository versions,
            Clock clock,
            ApprovalRejectAuditRecorder rejectAudit) {
        this.approvals = Objects.requireNonNull(approvals, "approvals 不能为 null");
        this.auditLog = Objects.requireNonNull(auditLog, "auditLog 不能为 null");
        this.applications = Objects.requireNonNull(applications, "applications 不能为 null");
        this.versions = Objects.requireNonNull(versions, "versions 不能为 null");
        this.clock = Objects.requireNonNull(clock, "clock 不能为 null");
        this.rejectAudit = Objects.requireNonNull(rejectAudit, "rejectAudit 不能为 null");
    }

    /**
     * 单元测试用装配：拒绝审计与业务审计走同一实现、同一事务。
     *
     * <p>仅供不需要 Spring 事务代理的内存级单元测试使用；<b>不提供</b>
     * {@code REQUIRES_NEW} 语义，不得据此断言"拒绝审计能扛住外层回滚"。
     */
    public ApprovalService(
            ApprovalRepository approvals,
            ApprovalAuditRepository auditLog,
            ApplicationRepository applications,
            ApplicationVersionRepository versions,
            Clock clock) {
        this(approvals, auditLog, applications, versions, clock,
                new ApprovalRejectAuditRecorder(auditLog));
    }

    /** 审批命令（expiresAt 可空 = 不过期）。 */
    public record ApproveCommand(long versionId, Instant expiresAt) {
    }

    /** 消费命令（必须回传审批时绑定的版本与哈希）。 */
    public record ConsumeCommand(long versionId, String contentHash) {
    }

    /**
     * 用户批准某个材料版本（创建即批准：用户主动提交是唯一入口）。
     *
     * <p>幂等：同一版本已有 APPROVED 记录时直接返回既有记录，不重复创建、不重复审计。
     *
     * <p><b>进程内临界区（E.6-C1）</b>：同一申请同一材料类型的
     * "幂等检查 → 旧批准作废 → 新批准插入"必须整体串行——否则两个并发请求
     * 分别批准不同版本时，各自都看不到对方的新批准，终态会并存两条 APPROVED
     * （E.6-C 最终审计项 2 FAIL）。JDBC 模式另由
     * {@link ApprovalRepository#lockApplicationForApproval} 取 {@code applications}
     * 父行锁实现跨实例串行化；本 JVM 锁只覆盖内存模式与同实例并发。
     */
    @Transactional(rollbackFor = Exception.class)
    public Approval approve(long userId, long applicationId, ApproveCommand command) {
        Objects.requireNonNull(command, "command 不能为 null");
        synchronized (approveLock) {
            // ① 先取父记录排他锁（E.7-F-E 方案 A）。
            //    【为什么要挪到第一位】MySQL 默认 REPEATABLE READ 下，事务的读视图是在
            //    **第一次一致性读**时建立的。原实现先做 applications.findByIdAndUserId
            //    （一致性读）再取锁，锁拿到时读视图已经定死在"对方提交之前"，于是后面的
            //    幂等/作废判断全部基于旧快照 —— 这才是 E.7-F-D 阶段五两个并发用例失败的根因。
            //    锁是当前读、不建立读视图；把它放到最前面，后续第一次普通读才会在
            //    "锁已到手、对方已提交"之后建立新视图。
            approvals.lockApplicationForApproval(userId, applicationId);

            // ② 锁后的存在性与归属校验（40409 / 40410），行为与改造前一致
            Application application = applications.findByIdAndUserId(applicationId, userId)
                    .orElseThrow(() -> new BusinessException(ApiErrorCode.APPLICATION_NOT_FOUND, null));
            // 版本归属（含 applicationId 与 userId 校验）：40410
            ApplicationVersion version = versions.findVersion(userId, application.id(), command.versionId());

            if (command.expiresAt() != null && !command.expiresAt().isAfter(clock.instant())) {
                throw new BusinessException(ApiErrorCode.INVALID_ARGUMENT, "审批有效期必须晚于当前时间");
            }

            // ③ 同一版本的历史审批判定（E.7-F-F-B / D-FF-01 裁决：方案 A）。
            //    冻结唯一键 uk_approvals_app_type_no (application_id, content_type, version_no)
            //    不含 status，一个 version_no 的键位一经占用就**永久属于那一行**。
            //    因此这里对"该版本是否已有审批行"做**全覆盖**判断：
            //      · 无行                  → 继续正常批准流程（⑤ 作废旧版本 → 插入）；
            //      · APPROVED              → 幂等返回原审批（不新建、不重复作废、不重复审计）；
            //      · VOIDED / CONSUMED 等  → 40911 明确拒绝，且**不触碰任何现有审批行**。
            //    【必须在 ⑤ 之前】否则会先把其他版本的 APPROVED 作废掉，再去撞唯一键。
            //    这里是**当前读**（FOR UPDATE）：必须看见并发事务已提交的同版本审批行。
            Optional<Approval> sameVersion = approvals.findByIdentityForUpdate(
                    userId, applicationId, version.id());
            if (sameVersion.isPresent()) {
                Approval existing = sameVersion.get();
                if (existing.status() == ApprovalStatus.APPROVED) {
                    return existing;
                }
                // 拒绝审计走独立事务（REQUIRES_NEW）：紧随其后的 throw 会回滚外层事务，
                // 若把审计留在外层就永远查不到"谁在反复重批一个已终结版本"。
                rejectAudit.recordReapprovalRejected(userId, applicationId, existing.id(),
                        version.kind().dbValue(), version.versionNo(),
                        existing.status().dbValue());
                throw new BusinessException(
                        ApiErrorCode.APPROVAL_VERSION_ALREADY_TERMINAL,
                        ApiErrorCode.APPROVAL_VERSION_ALREADY_TERMINAL.defaultMessage());
            }

            // ③.5 空正文不能批准（P2）：正文为空白时没有可绑定的材料内容，
            //    核验面板同样会报 FAILED「材料正文为空，无法核验」——批准空材料没有意义。
            //    放在 ③ 之后：同一版本已有 APPROVED 的历史空版本仍按幂等返回，不重复创建。
            if (version.content() == null || version.content().trim().isEmpty()) {
                throw new BusinessException(ApiErrorCode.APPROVAL_EMPTY_CONTENT,
                        ApiErrorCode.APPROVAL_EMPTY_CONTENT.defaultMessage());
            }

            // ④ 【E.10-C / N-1】目标版本必须仍是该申请的"当前版本"。
            //    【为什么必须在 ③ 之后】③ 处理的是"该版本已有审批行"（幂等 / 40911），
            //    那是更强的历史终态约束，必须先判；否则"新版本取代后重批旧版本"会从
            //    40911 退化成 42210（E.7-F-F-B 裁决与 JDBC 用例 B/C/D 都依赖 40911）。
            //    【为什么必须有这一步】③ 只在"该版本已有行"时拦截。若目标版本**从无审批行**
            //    且已被更新版本取代，旧实现会直接走到 ⑤——把当前版本的有效 APPROVED 全部作废，
            //    再给旧版本插一条永远无法消费（消费必 42210）的 APPROVED，并永久占用
            //    uk_approvals_app_type_no 的键位。这属于"旧版本批准动作破坏新版本审批"。
            //    【为什么用当前读】版本水位是决策依据：普通读会看到事务快照，
            //    并发编辑在快照后提交时会把已过时的版本误判为当前版本。
            //    调用时已持有 applications 父行锁，锁顺序 applications → application_versions 固定。
            Optional<ApplicationVersion> currentVersion = versions.findCurrentForUpdate(
                    userId, applicationId, version.kind());
            if (currentVersion.isPresent() && currentVersion.get().id() != version.id()) {
                // 拒绝审计走独立事务：紧随其后的 throw 会回滚外层事务
                rejectAudit.recordNonCurrentVersionRejected(userId, applicationId, version.id(),
                        version.kind().dbValue(), version.versionNo(),
                        currentVersion.get().versionNo(), version.contentHash());
                throw new BusinessException(
                        ApiErrorCode.APPROVAL_SUPERSEDED,
                        ApiErrorCode.APPROVAL_SUPERSEDED.defaultMessage());
            }

            // ⑤ 新批准取代旧批准（同申请同材料类型）。
            //    同样是当前读：漏看对方刚提交的 APPROVED 会导致两条有效批准并存。
            for (Approval stale : approvals.findApprovedByApplicationAndKindForUpdate(
                    userId, applicationId, version.kind().dbValue())) {
                if (stale.applicationVersionId() == version.id()) {
                    continue;
                }
                if (approvals.compareAndVoid(stale.id(), userId, ApprovalStatus.APPROVED) == 1) {
                    auditLog.append(userId, ApprovalAuditRepository.ACTION_APPROVAL_VOID, stale.id(),
                            stale.contentHash(), "superseded_by_new_approval");
                }
            }

            Instant now = clock.instant();
            // approvedBy 只取服务端可信身份（不接受客户端传值；Q-19 落地）
            Approval approval = approvals.insert(new Approval(
                    0L, userId, applicationId, version.id(), version.kind(),
                    version.contentHash(), version.versionNo(), ApprovalStatus.APPROVED,
                    now, userId, null, command.expiresAt(), now));
            auditLog.append(userId, ApprovalAuditRepository.ACTION_APPROVAL_REQUEST, approval.id(),
                    approval.contentHash(), null);
            return approval;
        }
    }

    /**
     * 单次消费审批（供后续执行流程调用；本阶段无执行入口）。
     *
     * <p><b>锁顺序（E.10-C / N-2）</b>：与 {@link #approve} 一致，
     * 顺序固定为 {@code applications} 父行 → {@code approvals} 行 → {@code application_versions} 行，
     * 不引入相反顺序：
     * <ol>
     *   <li>{@link #require} 只为取得 {@code applicationId}（该字段不可变，此读不参与任何决策）；</li>
     *   <li>{@code lockApplicationForApproval} 取父行锁——<b>在所有决策性读取之前</b>；</li>
     *   <li>{@link ApprovalRepository#findByIdAndUserIdForUpdate} 取审批行<b>当前读</b>（权威状态）；</li>
     *   <li>{@code findCurrentForUpdate} 取版本水位<b>当前读</b>。</li>
     * </ol>
     * <p><b>为什么必须这样（旧缺陷）</b>：旧实现的第一条语句是普通 {@code SELECT}，
     * 在 REPEATABLE READ 下立刻建立事务快照；随后读取版本水位用的仍是同一快照。
     * 若并发编辑在快照建立之后提交新版本，消费会看到旧水位 → 放行一个已被取代的审批
     * （与 E.7-F-D 批准的根因同类，只是发生在消费侧）。
     *
     * @throws BusinessException 40411 不存在/跨用户；40910 已消费或已作废；
     *                           42209 过期；42208 版本或哈希不匹配；42210 已被更新版本取代
     */
    @Transactional(rollbackFor = Exception.class)
    public Approval consume(long userId, long approvalId, ConsumeCommand command) {
        Objects.requireNonNull(command, "command 不能为 null");
        // ① 仅定位（取 applicationId）；application_id 不可变，此读不参与决策
        Approval located = require(userId, approvalId);
        // ② 先锁父申请行，顺序与 approve 相同：applications → approvals → application_versions
        approvals.lockApplicationForApproval(userId, located.applicationId());
        // ③ 锁后当前读：审批行的权威状态（绕过步骤①建立的快照）
        Approval approval = approvals.findByIdAndUserIdForUpdate(approvalId, userId)
                .orElseThrow(() -> new BusinessException(ApiErrorCode.APPROVAL_NOT_FOUND, null));
        Instant now = clock.instant();

        if (approval.status() != ApprovalStatus.APPROVED || approval.consumedAt() != null) {
            // 拒绝审计走独立事务（E.7-F-E）：否则下面的 throw 会把这条审计一起回滚掉
            rejectAudit.recordReject(userId, approvalId, approval.contentHash(),
                    "not_consumable:" + approval.status().dbValue());
            throw new BusinessException(ApiErrorCode.APPROVAL_STATE_CONFLICT, null);
        }
        if (approval.expiresAt() != null && !now.isBefore(approval.expiresAt())) {
            rejectAudit.recordReject(userId, approvalId, approval.contentHash(), "expired");
            throw new BusinessException(ApiErrorCode.APPROVAL_EXPIRED, null);
        }
        // 绑定校验：版本与哈希必须与审批时一致（内容变更后旧审批不得授权新内容）
        if (command.versionId() != approval.applicationVersionId()
                || command.contentHash() == null
                || !command.contentHash().equals(approval.contentHash())) {
            rejectAudit.recordReject(userId, approvalId, approval.contentHash(), "content_mismatch");
            throw new BusinessException(ApiErrorCode.APPROVAL_CONTENT_MISMATCH, null);
        }
        // 被更新版本取代：该申请该材料类型已有更新版本 → 旧审批不能授权
        // 【E.10-C / N-2】当前读：普通读会用步骤①建立的快照，漏看并发提交的新版本
        ApplicationVersion current = versions.findCurrentForUpdate(
                userId, approval.applicationId(), approval.contentType()).orElse(null);
        if (current != null && current.versionNo() > approval.versionNo()) {
            rejectAudit.recordReject(userId, approvalId, approval.contentHash(),
                    "superseded_by_newer_version");
            throw new BusinessException(ApiErrorCode.APPROVAL_SUPERSEDED, null);
        }

        // CAS：并发消费只有一次成功
        int updated = approvals.compareAndConsume(
                approvalId, userId, ApprovalStatus.APPROVED, now);
        if (updated != 1) {
            rejectAudit.recordReject(userId, approvalId, approval.contentHash(),
                    "concurrent_consume_lost");
            throw new BusinessException(ApiErrorCode.APPROVAL_STATE_CONFLICT, null);
        }
        auditLog.append(userId, ApprovalAuditRepository.ACTION_APPROVAL_CONSUME, approvalId,
                approval.contentHash(), null);
        return require(userId, approvalId);
    }

    /** 用户撤销审批（仅 APPROVED 可撤销）。 */
    @Transactional(rollbackFor = Exception.class)
    public Approval voidApproval(long userId, long approvalId) {
        Approval approval = require(userId, approvalId);
        if (approval.status() != ApprovalStatus.APPROVED) {
            throw new BusinessException(ApiErrorCode.APPROVAL_STATE_CONFLICT, null);
        }
        if (approvals.compareAndVoid(approvalId, userId, ApprovalStatus.APPROVED) != 1) {
            throw new BusinessException(ApiErrorCode.APPROVAL_STATE_CONFLICT, null);
        }
        auditLog.append(userId, ApprovalAuditRepository.ACTION_APPROVAL_VOID, approvalId,
                approval.contentHash(), "user_revoked");
        return require(userId, approvalId);
    }

    /** 按 id + 用户读取（跨用户 40411）。 */
    public Approval detail(long userId, long approvalId) {
        return require(userId, approvalId);
    }

    /** 某申请的审批列表（新→旧）。 */
    public List<Approval> listForApplication(long userId, long applicationId) {
        applications.findByIdAndUserId(applicationId, userId)
                .orElseThrow(() -> new BusinessException(ApiErrorCode.APPLICATION_NOT_FOUND, null));
        return approvals.findByUserId(userId).stream()
                .filter(approval -> approval.applicationId() == applicationId)
                .toList();
    }

    /** 某审批的审计轨迹（完整留痕查询）。 */
    public List<ApprovalAuditRepository.Entry> auditTrail(long userId, long approvalId) {
        require(userId, approvalId);
        return auditLog.forApproval(userId, approvalId);
    }

    private Approval require(long userId, long approvalId) {
        Optional<Approval> row = approvals.findByIdAndUserId(approvalId, userId);
        if (row.isEmpty()) {
            throw new BusinessException(ApiErrorCode.APPROVAL_NOT_FOUND, null);
        }
        return row.get();
    }
}
