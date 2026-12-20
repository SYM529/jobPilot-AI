package com.jobpilot.application.service;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Optional;

import org.springframework.transaction.annotation.Transactional;

import com.jobpilot.application.domain.Application;
import com.jobpilot.application.domain.ApplicationEnums;
import com.jobpilot.application.domain.ApplicationStatus;
import com.jobpilot.application.domain.ApplicationVersion;
import com.jobpilot.application.domain.ApplicationVersionCause;
import com.jobpilot.application.domain.ApplicationVersionKind;
import com.jobpilot.application.domain.GenerationClaimRef;
import com.jobpilot.application.domain.GenerationClaimRefRole;
import com.jobpilot.application.repository.ApplicationMaterialRepository;
import com.jobpilot.application.repository.ApplicationRepository;
import com.jobpilot.claim.domain.Claim;
import com.jobpilot.claim.domain.ClaimVerificationStatus;
import com.jobpilot.claim.service.ClaimService;
import com.jobpilot.common.api.ApiErrorCode;
import com.jobpilot.common.exception.BusinessException;
import com.jobpilot.job.repository.JobRepository;
import com.jobpilot.match.repository.JobMatchRepository;
import com.jobpilot.resume.repository.ResumeVersionRepository;

/**
 * 申请业务服务（E.6-A）。
 *
 * <h2>创建编排（每步失败都不留半成品）</h2>
 * <ol>
 *   <li>校验职位归属（404 40405）；</li>
 *   <li>校验简历版本归属（404 40404）；</li>
 *   <li>若提供匹配记录：校验其属于当前用户且 job_id / resume_version_id
 *       与申请一致（40406 / 422 42201）——冻结设计不落 job_match_id 列，
 *       一致性只在创建时校验；</li>
 *   <li>重复申请：UQ(user_id, job_id)（同一用户同一岗位仅一条，DB L386）
 *       → 409 40908（唯一键为并发最终保障）；</li>
 *   <li>写申请记录（drafted / manual）；</li>
 *   <li>创建首个材料版本（kind=resume；内容可为空草稿）。</li>
 * </ol>
 *
 * <h2>跨 Store 事务边界（如实报告）</h2>
 * <p>申请记录落 {@code applications} 表（V15），材料版本落 {@code application_versions}
 * （V16）。{@code jdbc} 模式下两者共用同一 {@code DataSource} 与事务管理器，
 * 由 {@code @Transactional} 保证"申请 + 首版本"原子提交；{@code memory} 模式下
 * 版本在进程内存中承载（重启丢失，见 {@code ApplicationMaterialStore}）。
 * 版本写入失败时异常传播使事务整体回滚，不留下"无版本的申请"。
 *
 * <h2>事实引用（D-1/D-2 硬约束）</h2>
 * <ul>
 *   <li>只引用真实存在且属于当前用户的 Claim（404 40407）；</li>
 *   <li>引用的是 <b>Claim 版本级 ID</b>（引用时点的版本），不保存 family ID
 *       后动态读最新内容冒充历史；</li>
 *   <li>verified 且族内最新才可引用（42206）；pending_identity 整族排除（42204）；
 *       未确认候选（needs_review）不是已验证事实（42206）；</li>
 *   <li>引用在版本保存时一次性定格（40909），历史版本引用不随后续修改变化；</li>
 *   <li>手动编辑的材料无法自动识别实际使用的 Claim → 不伪造引用，
 *       该版本"尚未追溯内容"（refs 为空）。</li>
 * </ul>
 */
public class ApplicationService {

    /** 材料正文长度上限（与简历版本一致的项目约定；冻结设计未另行规定）。 */
    public static final int MAX_CONTENT_LENGTH = 200_000;

    private final ApplicationRepository applications;

    private final JobRepository jobs;

    private final ResumeVersionRepository resumeVersions;

    private final JobMatchRepository jobMatches;

    private final ClaimService claimService;

    private final ApplicationMaterialRepository store;

    public ApplicationService(
            ApplicationRepository applications,
            JobRepository jobs,
            ResumeVersionRepository resumeVersions,
            JobMatchRepository jobMatches,
            ClaimService claimService,
            ApplicationMaterialRepository store) {
        this.applications = Objects.requireNonNull(applications, "applications 不能为 null");
        this.jobs = Objects.requireNonNull(jobs, "jobs 不能为 null");
        this.resumeVersions = Objects.requireNonNull(resumeVersions, "versions 不能为 null");
        this.jobMatches = Objects.requireNonNull(jobMatches, "jobMatches 不能为 null");
        this.claimService = Objects.requireNonNull(claimService, "claimService 不能为 null");
        this.store = Objects.requireNonNull(store, "store 不能为 null");
    }

    /** 创建命令。 */
    public record CreateCommand(
            long jobId, Long resumeVersionId, Long jobMatchId, String content, String notes) {
    }

    /** 创建申请（返回申请与首个材料版本）。 */
    @Transactional(rollbackFor = Exception.class)
    public CreatedApplication create(long userId, CreateCommand command) {
        Objects.requireNonNull(command, "command 不能为 null");
        if (command.jobId() <= 0) {
            throw new BusinessException(ApiErrorCode.INVALID_ARGUMENT, "jobId 必须为正整数");
        }
        // ① 职位归属
        jobs.findByIdAndUserId(command.jobId(), userId)
                .orElseThrow(() -> new BusinessException(ApiErrorCode.JOB_NOT_FOUND, null));
        // ② 简历版本归属（可空：允许先建草稿再补材料）
        if (command.resumeVersionId() != null) {
            resumeVersions.findByIdAndUser(command.resumeVersionId(), userId)
                    .orElseThrow(() -> new BusinessException(
                            ApiErrorCode.RESUME_VERSION_NOT_FOUND, null));
        }
        // ③ 匹配一致性（只校验，不落列——冻结设计无该列）
        if (command.jobMatchId() != null) {
            var match = jobMatches.findByIdAndUserId(command.jobMatchId(), userId)
                    .orElseThrow(() -> new BusinessException(ApiErrorCode.MATCH_NOT_FOUND, null));
            if (match.jobId() != command.jobId()
                    || (command.resumeVersionId() != null
                            && match.resumeVersionId() != command.resumeVersionId())) {
                throw new BusinessException(ApiErrorCode.BUSINESS_ERROR,
                        "匹配记录与申请的职位或简历版本不一致");
            }
        }
        // ④ 重复申请（UQ(user_id, job_id)）
        if (applications.findByUserIdAndJobId(userId, command.jobId()).isPresent()) {
            throw new BusinessException(ApiErrorCode.APPLICATION_ALREADY_EXISTS, null);
        }
        // ⑤ 申请记录（drafted / manual；投递前 applied_at 为空）
        Application application = applications.insert(new ApplicationRepository.NewApplication(
                userId, command.jobId(), command.resumeVersionId(),
                ApplicationStatus.DRAFTED, ApplicationEnums.Source.MANUAL, command.notes()));
        // ⑥ 首个材料版本（kind=resume；内容可为空草稿）
        // 跨 Store 一致性策略（E.6-A1，如实声明）：
        //  - 申请插入失败 → 版本尚未写入，零残留；
        //  - 版本写入失败 → 异常传播使 @Transactional **整体回滚**：
        //    jdbc 模式下申请行与版本行同事务提交/回滚；memory 模式下两者都未成功写入。
        //    catch 内的 softDelete 是**同一事务内的标记**，不是独立补偿——它随回滚一并
        //    消除，仅对无事务管理的仓储（测试替身）单独生效；
        //    两种情形终态一致：该行不存在。不得宣称独立补偿（E.6-A1a 更正）。
        String content = command.content() == null ? "" : command.content();
        try {
            // E.10-C / N-7：写首版本前显式取父行锁，保持"所有版本写入路径都先锁 applications"的
            // 统一协议。本行对本事务而言是"已持有的锁"（INSERT 新行本身持有排他锁直到提交），
            // 因此没有额外代价；显式化后协议可被测试断言，也不再依赖"读者自行推断 INSERT 的锁语义"。
            applications.lockByIdAndUserId(userId, application.id());
            ApplicationVersion firstVersion = store.appendVersion(
                    userId, application.id(), ApplicationVersionKind.RESUME,
                    content, ApplicationVersionCause.CREATE, "manual-create");
            return new CreatedApplication(application, firstVersion);
        } catch (RuntimeException ex) {
            // 同事务标记（见上）：随回滚消除，仅对无事务管理的仓储生效。
            // 补偿自身失败不得吞掉原始失败——原始异常为主、补偿异常为 suppressed
            try {
                applications.softDelete(userId, application.id());
            } catch (RuntimeException compensationFailure) {
                ex.addSuppressed(compensationFailure);
            }
            throw ex;
        }
    }

    /**
     * 为某个职位"创建或获取"申请（E.11 / E11-5：从职位进入定制材料流程的最小连接）。
     *
     * <p><b>为什么需要它</b>：材料生成以 {@code applicationId} 为入口，而职位详情页只知道
     * {@code jobId}。冻结模型里同一用户同一岗位只有一条申请
     * （{@code uk_applications_user_job}），因此这里做<b>幂等取用</b>：
     * 已有则直接返回，没有才创建，<b>不新增第二套材料生成实现</b>。
     *
     * <p><b>事务</b>：外层声明 {@code @Transactional}；内部 {@link #create} 是同类调用
     * （self-invocation），其 {@code @Transactional} 不会另开事务，而是加入本方法的事务
     * ——这正是需要的语义：申请与首个材料版本要么都在，要么都不在。
     *
     * <p><b>并发</b>：两个请求同时到达时，一个成功插入，另一个撞
     * {@code uk_applications_user_job} → 40908 → 本方法捕获并回读已存在的那条，
     * 因此对调用方表现为"同一个 applicationId"，不会产生重复申请。
     *
     * <p><b>简历版本绑定（E.11 修复）</b>：可选 {@code resumeVersionId}。
     * <ul>
     *   <li>新建且带版本：直接以该版本创建申请（走 {@link #create} 的归属校验）；</li>
     *   <li>已存在且尚未绑定、本次带版本：补写绑定（先校验版本归属当前用户）；</li>
     *   <li>已存在且已绑定：幂等返回原绑定，绝不覆盖（不因入口不同悄悄换版本）；</li>
     *   <li>不传版本：保持旧语义（未绑定申请照常创建/返回）。</li>
     * </ul>
     *
     * @throws BusinessException 40405 职位不存在/不属于当前用户；
     *         40404 简历版本不存在/不属于当前用户；其它创建期错误原样抛出
     */
    @Transactional(rollbackFor = Exception.class)
    public EnsuredApplication ensureForJob(long userId, long jobId) {
        return ensureForJob(userId, jobId, null);
    }

    /**
     * 为职位"创建或获取"申请，并可选绑定简历版本（{@code resumeVersionId} 可为 null）。
     *
     * <p>语义见 {@link #ensureForJob(long, long)} 的绑定说明：新建直接绑定；
     * 已有未绑定则补写（条件更新，先到者生效）；已绑定不覆盖。
     */
    @Transactional(rollbackFor = Exception.class)
    public EnsuredApplication ensureForJob(long userId, long jobId, Long resumeVersionId) {
        if (jobId <= 0) {
            throw new BusinessException(ApiErrorCode.INVALID_ARGUMENT, "jobId 必须为正整数");
        }
        if (resumeVersionId != null && resumeVersionId <= 0) {
            throw new BusinessException(
                    ApiErrorCode.INVALID_ARGUMENT, "resumeVersionId 必须为正整数");
        }
        Optional<Application> existing = applications.findByUserIdAndJobId(userId, jobId);
        if (existing.isPresent()) {
            return new EnsuredApplication(
                    bindIfUnbound(userId, existing.get(), resumeVersionId), false);
        }
        try {
            CreatedApplication created = create(userId,
                    new CreateCommand(jobId, resumeVersionId, null, "", null));
            return new EnsuredApplication(created.application(), true);
        } catch (BusinessException ex) {
            if (ex.errorCode() == ApiErrorCode.APPLICATION_ALREADY_EXISTS) {
                // 并发插入的落败方：回读赢家的那条记录（同一 (user, job) 唯一）；
                // 若赢家尚未绑定且本次带了版本，同样按"未绑定才补写"规则处理。
                return applications.findByUserIdAndJobId(userId, jobId)
                        .map(found -> new EnsuredApplication(
                                bindIfUnbound(userId, found, resumeVersionId), false))
                        .orElseThrow(() -> ex);
            }
            throw ex;
        }
    }

    /**
     * 已有申请、尚未绑定简历版本且本次带了版本时补写绑定；其它情况原样返回。
     *
     * <p>版本归属先校验（跨用户/不存在一律 {@code RESUME_VERSION_NOT_FOUND}，不泄露存在性）；
     * 取父行锁后做条件更新，已被并发绑定时不覆盖，回读以库中现值为准。
     */
    private Application bindIfUnbound(long userId, Application application, Long resumeVersionId) {
        if (resumeVersionId == null || application.resumeVersionId() != null) {
            return application;
        }
        resumeVersions.findByIdAndUser(resumeVersionId, userId)
                .orElseThrow(() -> new BusinessException(
                        ApiErrorCode.RESUME_VERSION_NOT_FOUND, null));
        applications.lockByIdAndUserId(userId, application.id());
        applications.bindResumeVersionIfUnbound(userId, application.id(), resumeVersionId);
        return applications.findByIdAndUserId(application.id(), userId).orElse(application);
    }

    /** "创建或获取"结果：{@code created=false} 表示复用了已存在的申请。 */
    public record EnsuredApplication(Application application, boolean created) {
    }

    /** 分页列表。 */
    public ApplicationRepository.Page list(
            long userId, ApplicationStatus status, int page, int pageSize) {
        return applications.findByUserId(userId,
                new ApplicationRepository.Query(status, Math.max(page, 1),
                        Math.min(Math.max(pageSize, 1), 100)));
    }
    /** 详情（申请 + 全部版本 + 历史丢失判定）。 */
    public ApplicationDetail detail(long userId, long applicationId) {
        Application application = requireApplication(userId, applicationId);
        List<ApplicationVersion> versions = store.findVersions(userId, applicationId);
        return new ApplicationDetail(application, versions, versionHistoryLostLikely(application, versions));
    }

    /**
     * 版本历史丢失判定（E.6-A1，如实信号，不猜测）：
     * 申请创建于 Store 启动之后（本次服务运行期内创建）却没有任何版本
     * → 该申请本应有首版本，历史大概率因异常/重启丢失；
     * 申请创建于 Store 启动之前（历史运行期创建）而无版本 → 只能说明
     * 本运行期尚未编辑过，不代表历史丢失。
     */
    /**
     * 版本历史丢失判定（E.6-A1a 修正后的<b>启发式</b>信号，不保证识别所有丢失原因）。
     *
     * <p>判定依据：创建流程（{@link #create}）总是产生首个材料版本，因此
     * "当前 Store 中没有任何版本"本身就意味着历史不可用——无论申请是新是旧：
     * <ul>
     *   <li>本次运行期创建的申请无版本 → 创建异常或历史丢失；</li>
     *   <li>历史运行期（重启前）创建的申请无版本 → 重启导致内存历史丢失
     *       （或该申请创建于 E.6-A 功能上线前，同样视为"历史不可用"）。</li>
     * </ul>
     * <p>信号只表达"历史不可用"，<b>不区分</b>具体丢失原因，不虚构版本、
     * 不自动生成替代版本；前端须明示该提示。原有基于
     * {@code startedAt} 的时间比较已移除——它无法识别重启后旧申请（场景 B）。
     */
    private boolean versionHistoryLostLikely(Application application, List<ApplicationVersion> versions) {
        return versions.isEmpty();
    }

    /** 版本列表（只读；历史版本正文原样）。 */
    public List<ApplicationVersion> versions(long userId, long applicationId) {
        requireApplication(userId, applicationId);
        return store.findVersions(userId, applicationId);
    }

    /** 单个版本详情（校验 applicationId 与 userId）。 */
    public ApplicationVersion version(long userId, long applicationId, long versionId) {
        requireApplication(userId, applicationId);
        return store.findVersion(userId, applicationId, versionId);
    }

    /** 编辑命令。 */
    public record EditCommand(ApplicationVersionKind kind, String content) {
    }

    /**
     * 编辑材料 = 追加新版本（旧版本正文与哈希原样保留；versionNo 按 kind 递增）。
     *
     * <p><b>事务与锁（E.10-C / N-7）</b>：本方法原先是"无事务 + 直接 INSERT"，
     * JDBC 下版本行立即提交、且不持有任何父行锁，与审批/生成路径的水位判定无法互斥。
     * 现在：
     * <ol>
     *   <li>{@code @Transactional(rollbackFor = Exception.class)} —— 锁、上限检查、INSERT 同事务；</li>
     *   <li>在 {@link com.jobpilot.application.repository.ApplicationRepository#lockByIdAndUserId}
     *       持锁期间完成"读水位 → 判上限（42211）→ 分配 versionNo → INSERT"；</li>
     *   <li>锁顺序与审批一致：{@code applications → application_versions}。</li>
     * </ol>
     * <b>代理生效前提</b>：本方法由 {@code ApplicationController} 经 Spring Bean 调用
     * （{@code ApplicationConfiguration} 中 {@code @Bean} 注册，注入的是代理），
     * <b>不是</b>同类内部 self-invocation；若将来出现 {@code this.editContent(...)}，
     * 事务与锁会静默失效。
     *
     * <p><b>业务语义不变</b>：不做内容改写、不自动 void 旧审批（N-3 裁决），
     * 旧审批仍靠消费时水位判定（42210）失效。
     */
    @Transactional(rollbackFor = Exception.class)
    public ApplicationVersion editContent(long userId, long applicationId, EditCommand command) {
        requireApplication(userId, applicationId);
        Objects.requireNonNull(command, "command 不能为 null");
        Objects.requireNonNull(command.kind(), "kind 不能为 null");
        if (command.content() == null || command.content().isBlank()) {
            throw new BusinessException(ApiErrorCode.INVALID_ARGUMENT, "材料内容不能为空白");
        }
        if (command.content().length() > MAX_CONTENT_LENGTH) {
            throw new BusinessException(ApiErrorCode.INVALID_ARGUMENT,
                    "材料内容不得超过 " + MAX_CONTENT_LENGTH + " 字符");
        }
        // 父行锁：必须在"读当前水位 / 判上限 / 分配 versionNo / INSERT"之前取得，
        // 且与审批路径使用同一行、同一顺序（applications → application_versions）。
        applications.lockByIdAndUserId(userId, applicationId);
        return store.appendVersion(userId, applicationId, command.kind(),
                command.content(), ApplicationVersionCause.USER_EDIT, "manual-edit");
    }

    /** 引用记录命令。 */
    public record RefCommand(int bulletIndex, String claimId, String evidenceId, String role) {
    }

    /**
     * 记录引用快照（版本保存时一次性定格；全部 D-1/D-2 校验在此完成）。
     *
     * @throws BusinessException 40407 证据不存在 / 40410 版本不存在 / 40909 已定格 /
     *                          42204 身份待定 / 42206 事实不可引用 / 42201 引用与事实不符
     */
    public List<GenerationClaimRef> recordRefs(
            long userId, long applicationId, long applicationVersionId,
            List<RefCommand> commands) {
        requireApplication(userId, applicationId);
        ApplicationVersion version = store.findVersion(userId, applicationId, applicationVersionId);
        if (commands == null || commands.isEmpty()) {
            throw new BusinessException(ApiErrorCode.INVALID_ARGUMENT, "引用列表不能为空");
        }
        List<com.jobpilot.application.repository.GenerationClaimRefRepository.NewRef> refs =
                new ArrayList<>();
        for (RefCommand command : commands) {
            // ① Claim 存在且属于当前用户（版本级 ID，绝不保存 family ID）
            Claim claim = claimService.find(userId, command.claimId())
                    .orElseThrow(() -> new BusinessException(ApiErrorCode.CLAIM_NOT_FOUND, null));
            // ② pending_identity 整族排除（42204）
            var detail = claimService.detail(userId, claim.claimId());
            if (!detail.identity().allowsNormalConsumption()) {
                throw new BusinessException(ApiErrorCode.CLAIM_IDENTITY_PENDING, null);
            }
            // ③ verified 且族内最新（D-1：不回退旧 verified；未确认候选不是已验证事实）
            if (claim.verificationStatus() != ClaimVerificationStatus.VERIFIED) {
                throw new BusinessException(ApiErrorCode.CLAIM_NOT_ADMISSIBLE, null);
            }
            int latestVersionNo = detail.versions().stream()
                    .mapToInt(Claim::versionNo).max().orElse(claim.versionNo());
            if (claim.versionNo() < latestVersionNo) {
                throw new BusinessException(ApiErrorCode.CLAIM_NOT_ADMISSIBLE, null);
            }
            // ④ evidenceId 若提供：必须属于该 Claim 且属于当前用户
            if (command.evidenceId() != null) {
                boolean owned = detail.evidence().stream()
                        .anyMatch(row -> row.evidenceId().equals(command.evidenceId()));
                if (!owned) {
                    throw new BusinessException(ApiErrorCode.BUSINESS_ERROR,
                            "证据与该事实不匹配");
                }
            }
            refs.add(new com.jobpilot.application.repository
                    .GenerationClaimRefRepository.NewRef(
                    command.bulletIndex(), claim.claimId(), command.evidenceId(),
                    GenerationClaimRefRole.fromDbValue(command.role())));
        }
        // 主键由仓储分配（内存=序列，JDBC=自增），返回真实记录
        return store.save(userId, applicationVersionId, refs);
    }

    /** 某版本的事实引用快照（原样返回；无引用 = 尚未追溯内容）。 */
    public List<GenerationClaimRef> refs(long userId, long applicationId, long applicationVersionId) {
        requireApplication(userId, applicationId);
        store.findVersion(userId, applicationId, applicationVersionId);
        return store.findRefs(userId, applicationVersionId);
    }

    private Application requireApplication(long userId, long applicationId) {
        return applications.findByIdAndUserId(applicationId, userId)
                .orElseThrow(() -> new BusinessException(ApiErrorCode.APPLICATION_NOT_FOUND, null));
    }

    /** 创建结果。 */
    public record CreatedApplication(Application application, ApplicationVersion firstVersion) {
    }

    /** 详情视图（versionHistoryLostLikely=true 表示版本历史可能因重启/异常丢失，前端须明示）。 */
    public record ApplicationDetail(
            Application application,
            List<ApplicationVersion> versions,
            boolean versionHistoryLostLikely) {
    }
}
