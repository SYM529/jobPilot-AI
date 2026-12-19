package com.jobpilot.application.service;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

import org.springframework.transaction.support.TransactionCallback;
import org.springframework.transaction.support.TransactionOperations;

import com.jobpilot.application.domain.Application;
import com.jobpilot.application.domain.ApplicationVersion;
import com.jobpilot.application.domain.ApplicationVersionCause;
import com.jobpilot.application.domain.ApplicationVersionKind;
import com.jobpilot.application.domain.GenerationClaimRef;
import com.jobpilot.application.domain.GenerationClaimRefRole;
import com.jobpilot.application.repository.ApplicationMaterialRepository;
import com.jobpilot.application.repository.ApplicationRepository;
import com.jobpilot.claim.domain.ClaimEvidence;
import com.jobpilot.claim.domain.EvidenceType;
import com.jobpilot.claim.service.ClaimService;
import com.jobpilot.common.api.ApiErrorCode;
import com.jobpilot.common.exception.BusinessException;
import com.jobpilot.job.domain.Job;
import com.jobpilot.job.repository.JobRepository;
import com.jobpilot.match.api.MatchViews;
import com.jobpilot.match.repository.JobMatchRepository;
import com.jobpilot.match.service.MatchReportCodec;
import com.jobpilot.match.domain.JobMatch;
import com.jobpilot.resume.domain.ResumeVersion;
import com.jobpilot.resume.repository.ResumeVersionRepository;

/**
 * 申请材料生成服务（E.6-B1-b 结构化契约；D6/D8 已批准）。
 *
 * <h2>编排顺序（失败零半成品）</h2>
 * <ol>
 *   <li>加载申请（404 40409）→ 职位（40405）→ 绑定简历版本（40404，可空）；
 *       全部经租户归属校验，userId 只来自认证上下文；</li>
 *   <li>可选匹配：必须属于当前用户且 jobId / resumeVersionId 与申请一致
 *       （40406 / 42201——复用创建语义；缺失按 E.6-B0 降级为无要求上下文）；</li>
 *   <li>{@code claimService.factsForGeneration} 取可用事实
 *       （D-1/D-2/pending 全部由既有准入代码裁决，本类不另写过滤）；</li>
 *   <li><b>D6</b>：查询成功但事实为空 → 422 42207，不创建任何版本/引用；
 *       内部异常（证据校验失败、数据库异常）<b>失败关闭</b>传播原始异常，
 *       绝不伪装成"没有可用事实"；</li>
 *   <li>简历摘录证据逐字锚点校验（与简历版本正文比对；失败 → 500 50001
 *       数据完整性失败关闭）；</li>
 *   <li><b>结构化选择</b>：生成器只返回 Claim ID 有序集合
 *       （{@code Selection}，无文本通道）；服务端校验非空、无重复、
 *       每个 ID ∈ 服务端分配集合（未知/跨用户/重复 → 500 50001 fail-closed）；</li>
 *   <li><b>服务端组装</b>：事实文本由服务端从 Claim 原文构造，content 由
 *       {@code MaterialContentAssembler} 固定骨架确定性组装——生成器
 *       无正文输出通道（E.6-B1-a2 自由文本缺口结构性消除）；</li>
 *   <li>创建不可变版本（generator=generation:local-template-v1）；</li>
 *   <li>引用快照从组装结果的 statedClaimIds 构造、一次性绑定该 versionId；
 *       失败 → {@code removeVersion} 精确补偿（只删本次版本），补偿失败
 *       以 suppressed 附加、原始异常为主；</li>
 *   <li>两步均成功才返回生成成功；状态仍为 drafted——
 *       <b>生成成功 ≠ 人工批准 ≠ 已投递</b>。</li>
 * </ol>
 *
 * <p><b>锁与事务协议（E.10-C / N-7）</b>：①–⑤ 是<b>准备阶段</b>——不持锁、不开启数据库事务，
 * 可能含 AI 服务网络调用；⑥–⑦ 是<b>提交阶段</b>——由 {@link #commit} 在单个事务内先取
 * {@code applications} 父行排他锁，再在当前读下判水位与上限、写版本、写引用，锁随事务提交释放。
 * 锁顺序与审批路径一致（{@code applications → application_versions}）。
 *
 * <p><b>content 与 refs 同源（构造保证）</b>：refs 从 assembler 输出的
 * {@code statedClaimIds} 构造——每条事实都对应引用、每个引用都实际出现在
 * content 中，不存在第三份数据。
 *
 * <p><b>持久化与事务边界（按 {@code app.persistence.mode} 分模式；E.7-E 起）</b>：
 * 版本与引用统一经 {@link ApplicationMaterialRepository} 端口写入，实现由模式互斥装配
 * （{@code memory} = {@code ApplicationMaterialStore}；{@code jdbc} =
 * {@code JdbcApplicationMaterialRepository}），本服务不含任何模式分支：
 * <ul>
 *   <li><b>memory</b>：申请记录在数据库，版本/引用在进程内 Store（synchronized + 内存表）。
 *       两套存储<b>不在同一事务</b>——版本创建后写引用失败时，靠
 *       {@code removeVersion} 精确补偿（只删本次版本）；补偿本身失败则以 suppressed
 *       附加、原始异常为主。commit 时点失败窗口客观存在，
 *       本服务不宣称跨 Store 原子性。</li>
 *   <li><b>jdbc</b>：申请、版本、引用同库。只有<b>提交阶段</b>由
 *       {@code TransactionTemplate} 开启事务（准备阶段含 AI 选择，不占用数据库连接）；
 *       {@code appendVersion} / {@code save} / {@code removeVersion} 均为
 *       {@code REQUIRED}（{@code JdbcApplicationMaterialRepository} 上的
 *       {@code @Transactional} 方法加入同一物理事务）——任一步失败整体回滚，
 *       不留下版本或引用。该模式下 {@code removeVersion} 补偿仍会执行，
 *       但事务最终整体回滚：原子性来自事务，补偿只是与 memory 模式共用的失败路径。</li>
 * </ul>
 */
public class MaterialGenerationService {

    private final ApplicationRepository applications;

    private final JobRepository jobs;

    private final ResumeVersionRepository resumeVersions;

    private final JobMatchRepository jobMatches;

    private final ClaimService claimService;

    private final ApplicationMaterialRepository store;

    private final MaterialGenerator generator;

    private final MaterialContentAssembler assembler;

    /** JD 定向优化（重排/标注/摘要）；仅 jdTailored=true 时使用。 */
    private final JdTailoringService jdTailoring;

    /** 从已落库的匹配报告解码命中信息（复用，不另算关键词）。 */
    private final MatchReportCodec matchReportCodec;

    /**
     * 提交阶段的事务执行器：{@code jdbc} 模式为 {@code TransactionTemplate}，
     * {@code memory} 模式为 {@code null}（直接执行，不开启数据库事务）。
     */
    private final TransactionOperations transactions;

    public MaterialGenerationService(
            ApplicationRepository applications,
            JobRepository jobs,
            ResumeVersionRepository resumeVersions,
            JobMatchRepository jobMatches,
            ClaimService claimService,
            ApplicationMaterialRepository store,
            MaterialGenerator generator) {
        this(applications, jobs, resumeVersions, jobMatches, claimService, store,
                generator, new MaterialContentAssembler(), null);
    }

    public MaterialGenerationService(
            ApplicationRepository applications,
            JobRepository jobs,
            ResumeVersionRepository resumeVersions,
            JobMatchRepository jobMatches,
            ClaimService claimService,
            ApplicationMaterialRepository store,
            MaterialGenerator generator,
            MaterialContentAssembler assembler) {
        this(applications, jobs, resumeVersions, jobMatches, claimService, store,
                generator, assembler, null);
    }

    public MaterialGenerationService(
            ApplicationRepository applications,
            JobRepository jobs,
            ResumeVersionRepository resumeVersions,
            JobMatchRepository jobMatches,
            ClaimService claimService,
            ApplicationMaterialRepository store,
            MaterialGenerator generator,
            MaterialContentAssembler assembler,
            TransactionOperations transactions) {
        // 兼容构造器：仅用于非 JD 单测；JD 路径需经全参构造器注入 MatchReportCodec。
        this(applications, jobs, resumeVersions, jobMatches, claimService, store,
                generator, assembler, new JdTailoringService(), null, transactions);
    }

    public MaterialGenerationService(
            ApplicationRepository applications,
            JobRepository jobs,
            ResumeVersionRepository resumeVersions,
            JobMatchRepository jobMatches,
            ClaimService claimService,
            ApplicationMaterialRepository store,
            MaterialGenerator generator,
            MaterialContentAssembler assembler,
            JdTailoringService jdTailoring,
            MatchReportCodec matchReportCodec,
            TransactionOperations transactions) {
        this.applications = Objects.requireNonNull(applications, "applications 不能为 null");
        this.jobs = Objects.requireNonNull(jobs, "jobs 不能为 null");
        this.resumeVersions = Objects.requireNonNull(resumeVersions, "versions 不能为 null");
        this.jobMatches = Objects.requireNonNull(jobMatches, "jobMatches 不能为 null");
        this.claimService = Objects.requireNonNull(claimService, "claimService 不能为 null");
        this.store = Objects.requireNonNull(store, "store 不能为 null");
        this.generator = Objects.requireNonNull(generator, "generator 不能为 null");
        this.assembler = Objects.requireNonNull(assembler, "assembler 不能为 null");
        this.jdTailoring = Objects.requireNonNull(jdTailoring, "jdTailoring 不能为 null");
        // 允许为 null：兼容构造器（非 JD 单测）不解码报告；JD 路径在 generate 中 fail-fast。
        this.matchReportCodec = matchReportCodec;
        this.transactions = transactions;
    }

    /** HR 消息长度上限（不可信输入，仅用于确认收到，不回显）。 */
    public static final int MAX_HR_MESSAGE_LENGTH = 4000;

    /** 生成命令（客户端只提供材料类型、可选匹配上下文标识与可选 HR 消息）。 */
    public record GenerateCommand(
            ApplicationVersionKind kind, Long matchId, String hrMessage, boolean jdTailored) {

        /** 不含 HR 消息的便捷构造（非 REPLY 材料使用）。 */
        public GenerateCommand(ApplicationVersionKind kind, Long matchId) {
            this(kind, matchId, null, false);
        }

        /** 兼容旧调用：不含 JD 优化标志（默认 false，行为不变）。 */
        public GenerateCommand(ApplicationVersionKind kind, Long matchId, String hrMessage) {
            this(kind, matchId, hrMessage, false);
        }
    }

    /** 生成结果（版本 + 引用快照 + 明示语义）。 */
    public record GenerationOutcome(
            ApplicationVersion version,
            List<GenerationClaimRef> refs,
            String generator,
            String notice) {
    }

    /** 生成申请材料（准备阶段不开启事务；提交阶段见 {@link #commit}）。 */
    public GenerationOutcome generate(long userId, long applicationId, GenerateCommand command) {
        Objects.requireNonNull(command, "command 不能为 null");
        Objects.requireNonNull(command.kind(), "kind 不能为 null");

        // ⓪ HR 消息（不可信输入）：仅 REPLY 允许；trim 后长度受限。
        //   消息原文只用于"是否附安全确认语"，绝不进入 content（不回显/不转述）。
        String hrMessage = command.hrMessage() == null ? null : command.hrMessage().trim();
        if (hrMessage != null && hrMessage.isEmpty()) {
            hrMessage = null;
        }
        if (hrMessage != null) {
            if (command.kind() != ApplicationVersionKind.REPLY) {
                throw new BusinessException(ApiErrorCode.INVALID_ARGUMENT,
                        "仅 HR 回复材料支持传入 HR 消息");
            }
            if (hrMessage.length() > MAX_HR_MESSAGE_LENGTH) {
                throw new BusinessException(ApiErrorCode.INVALID_ARGUMENT,
                        "HR 消息长度不能超过 " + MAX_HR_MESSAGE_LENGTH + " 字符");
            }
        }

        // ① 上下文加载（全部租户归属校验）
        Application application = applications.findByIdAndUserId(applicationId, userId)
                .orElseThrow(() -> new BusinessException(ApiErrorCode.APPLICATION_NOT_FOUND, null));
        Job job = jobs.findByIdAndUserId(application.jobId(), userId)
                .orElseThrow(() -> new BusinessException(ApiErrorCode.JOB_NOT_FOUND, null));
        ResumeVersion resumeVersion = null;
        if (application.resumeVersionId() != null) {
            resumeVersion = resumeVersions.findByIdAndUser(application.resumeVersionId(), userId)
                    .orElseThrow(() -> new BusinessException(
                            ApiErrorCode.RESUME_VERSION_NOT_FOUND, null));
        }
        JobMatch match = null;
        if (command.matchId() != null) {
            match = jobMatches.findByIdAndUserId(command.matchId(), userId)
                    .orElseThrow(() -> new BusinessException(ApiErrorCode.MATCH_NOT_FOUND, null));
            if (match.jobId() != application.jobId()
                    || (application.resumeVersionId() != null
                            && match.resumeVersionId() != application.resumeVersionId())) {
                throw new BusinessException(ApiErrorCode.BUSINESS_ERROR,
                        "匹配记录与申请的职位或简历版本不一致");
            }
        }

        // ①b JD 定向优化前置校验（fail-closed）：必须 resume + 有匹配报告 + 版本一致。
        //    无匹配报告时拒绝——不伪造"命中"，如实要求先发起匹配。
        if (command.jdTailored()) {
            if (command.kind() != ApplicationVersionKind.RESUME) {
                throw new BusinessException(ApiErrorCode.INVALID_ARGUMENT,
                        "JD 定向优化仅支持简历（resume）材料");
            }
            if (match == null) {
                throw new BusinessException(ApiErrorCode.INVALID_ARGUMENT,
                        "JD 定向优化需要 matchId：请先为该职位发起匹配，再从匹配结果进入");
            }
        }

        // ② 可用事实（D-1/D-2/pending 由既有准入代码裁决）
        List<ClaimService.AdmittedFact> facts =
                claimService.factsForGeneration(userId, application.resumeVersionId());
        if (facts.isEmpty()) {
            // D6：查询成功但确实没有可用事实 → 422；其余异常在上方自然传播（失败关闭）
            // 未绑定简历版本时事实来源整体缺席，若仍提示「先去事实库确认」会把用户引向错处。
            if (application.resumeVersionId() == null) {
                throw new BusinessException(
                        ApiErrorCode.NO_ADMISSIBLE_FACTS,
                        "该申请未绑定简历版本，没有可用的事实来源；请先为该职位发起匹配，"
                                + "再从匹配结果进入材料工作区（会绑定简历版本）");
            }
            throw new BusinessException(ApiErrorCode.NO_ADMISSIBLE_FACTS, null);
        }

        // ③ 简历摘录证据逐字锚点校验（失败关闭——数据完整性问题不伪装成 422）
        verifyAnchors(facts, resumeVersion);

        // ④ 结构化选择：生成器只返回 Claim ID 有序集合（无文本通道）
        List<MaterialGenerator.Slot> slots = facts.stream()
                .map(fact -> new MaterialGenerator.Slot(
                        fact.claim().claimId(), fact.claim().claimType().dbValue()))
                .toList();
        MaterialGenerator.Selection selection =
                generator.selectFacts(userId, command.kind(), slots);
        List<ClaimService.AdmittedFact> orderedFacts = validateSelection(selection, facts);

        // ⑤ 服务端组装：文本来自 Claim 原文，骨架固定（生成器无正文通道）
        List<MaterialContentAssembler.StatedFact> statedFacts = new ArrayList<>();
        for (ClaimService.AdmittedFact fact : orderedFacts) {
            statedFacts.add(new MaterialContentAssembler.StatedFact(
                    fact.claim().claimId(),
                    fact.claim().claimType().dbValue(),
                    fact.claim().claimText()));
        }

        String generatorTag = "generation:" + generator.generatorId();
        MaterialContentAssembler.Assembled assembled;
        if (command.jdTailored()) {
            if (matchReportCodec == null) {
                throw new BusinessException(ApiErrorCode.INTERNAL_ERROR,
                        "JD 定向优化未装配匹配报告解码器（配置错误，已关闭）");
            }
            // JD 优化：从既有报告解码命中 → 重排事实（仅顺序）+ 独立标注/摘要。
            // 事实文本仍逐字取自 Claim，标注不拼入正文。
            MatchViews.Report report = matchReportCodec.decode(match);
            JdTailoringService.Tailoring tailored = jdTailoring.tailor(report, orderedFacts);
            List<ClaimService.AdmittedFact> reordered = reorderFacts(orderedFacts, tailored.orderedClaimIds());
            List<MaterialContentAssembler.StatedFact> reorderedStated = new ArrayList<>();
            for (ClaimService.AdmittedFact fact : reordered) {
                reorderedStated.add(new MaterialContentAssembler.StatedFact(
                        fact.claim().claimId(), fact.claim().claimType().dbValue(),
                        fact.claim().claimText()));
            }
            assembled = assembler.assembleJdTailored(
                    job.title(), job.company(), reorderedStated,
                    tailored.annotations(), tailored.summaryBlock());
            orderedFacts = reordered;
            generatorTag = "generation:jd-tailored-v1";
        } else {
            assembled = assembler.assemble(
                    command.kind(), job.title(), job.company(), statedFacts, hrMessage);
        }

        // ⑥–⑦ 提交阶段：仅这一步写库，放进事务；准备阶段（含可能的 AI 选择）在事务外。
        final List<ClaimService.AdmittedFact> committedFacts = orderedFacts;
        final String committedTag = generatorTag;
        return inTransaction(status -> commit(
                userId, applicationId, command, assembled, committedFacts, committedTag));
    }

    /** 按目标 claimId 顺序重排事实（不改动任何事实内容）。 */
    private static List<ClaimService.AdmittedFact> reorderFacts(
            List<ClaimService.AdmittedFact> facts, List<String> orderedClaimIds) {
        Map<String, ClaimService.AdmittedFact> byId = new LinkedHashMap<>();
        for (ClaimService.AdmittedFact fact : facts) {
            byId.put(fact.claim().claimId(), fact);
        }
        List<ClaimService.AdmittedFact> out = new ArrayList<>();
        for (String claimId : orderedClaimIds) {
            ClaimService.AdmittedFact fact = byId.get(claimId);
            if (fact != null) {
                out.add(fact);
            }
        }
        return List.copyOf(out);
    }

    /**
     * 提交阶段：取父行锁 → 当前读水位 → 写版本 → 写引用（同一物理事务）。
     *
     * <p>【E.10-C / N-7：锁的位置】父行锁必须晚于生成器的（可能走网络的）选择、
     * 早于第一次版本水位读取；锁持有到事务结束。这样既满足"锁在版本水位决策之前"，
     * 又不会因为一次慢请求长时间占住父行或数据库连接。
     */
    private GenerationOutcome commit(
            long userId, long applicationId, GenerateCommand command,
            MaterialContentAssembler.Assembled assembled,
            List<ClaimService.AdmittedFact> orderedFacts,
            String generatorTag) {
        applications.lockByIdAndUserId(userId, applicationId);
        // cause（E.7-D）：业务动作口径——该 kind 尚无版本 = 首次生成（CREATE）；
        // 已有版本 = 重新生成（REGENERATE）。生成器标识放 generator，二者不混用。
        // 【N-7】当前读：准备阶段的读取发生在事务外（可能已过期），这里必须在
        // 锁内用 FOR UPDATE 的当前读判定水位，不能依赖外部快照。
        ApplicationVersionCause cause = store
                .findCurrentForUpdate(userId, applicationId, command.kind())
                .isPresent()
                ? ApplicationVersionCause.REGENERATE
                : ApplicationVersionCause.CREATE;
        ApplicationVersion version = store.appendVersion(
                userId, applicationId, command.kind(), assembled.content(),
                cause, generatorTag);

        // ⑦ 引用快照从组装结果构造（同源）、一次性绑定确切 versionId；
        //    失败 → 精确补偿本次版本（jdbc 下事务整体回滚，补偿与事务共用失败路径）
        try {
            List<GenerationClaimRef> refs =
                    buildAndRecordRefs(userId, version, assembled, orderedFacts);
            return new GenerationOutcome(version, refs, generatorTag, notice());
        } catch (RuntimeException ex) {
            try {
                store.removeVersion(userId, applicationId, version.id());
            } catch (RuntimeException compensationFailure) {
                ex.addSuppressed(compensationFailure);
            }
            throw ex;
        }
    }

    /** 提交阶段事务：jdbc 用 TransactionTemplate；memory（无事务管理器）直接执行。 */
    private <T> T inTransaction(TransactionCallback<T> callback) {
        if (transactions == null) {
            return callback.doInTransaction(null);
        }
        return transactions.execute(callback);
    }

    /**
     * 校验生成器选择结果（不信任生成器自报内容）：
     * 非空、无重复、每个 Claim ID ∈ 服务端分配集合——全部 fail-closed。
     * 返回按选择顺序排列的服务端准入事实（文本在组装阶段从原文构造）。
     */
    private List<ClaimService.AdmittedFact> validateSelection(
            MaterialGenerator.Selection selection, List<ClaimService.AdmittedFact> facts) {
        if (selection == null || selection.orderedClaimIds() == null
                || selection.orderedClaimIds().isEmpty()) {
            throw new BusinessException(ApiErrorCode.INTERNAL_ERROR,
                    "生成器未选择任何事实（已关闭）");
        }
        Map<String, ClaimService.AdmittedFact> byClaimId = new LinkedHashMap<>();
        for (ClaimService.AdmittedFact fact : facts) {
            byClaimId.put(fact.claim().claimId(), fact);
        }
        Set<String> seen = new HashSet<>();
        List<ClaimService.AdmittedFact> ordered = new ArrayList<>();
        for (String claimId : selection.orderedClaimIds()) {
            if (claimId == null) {
                throw new BusinessException(ApiErrorCode.INTERNAL_ERROR,
                        "生成器返回空 Claim 标识（已关闭）");
            }
            if (!byClaimId.containsKey(claimId)) {
                // 未知 / 跨用户 / 过期 Claim：不在服务端分配集合 → 拒绝（fail-closed）
                throw new BusinessException(ApiErrorCode.INTERNAL_ERROR,
                        "生成结果引用了未知事实（已关闭）");
            }
            if (!seen.add(claimId)) {
                // 同一 Claim 重复引用：拒绝（fail-closed）
                throw new BusinessException(ApiErrorCode.INTERNAL_ERROR,
                        "生成结果重复引用同一事实（已关闭）");
            }
            ordered.add(byClaimId.get(claimId));
        }
        return List.copyOf(ordered);
    }

    /** 简历摘录证据逐字校验：与简历版本正文比对（user_statement 无锚点，跳过）。 */
    private void verifyAnchors(
            List<ClaimService.AdmittedFact> facts, ResumeVersion resumeVersion) {
        for (ClaimService.AdmittedFact fact : facts) {
            for (ClaimEvidence row : fact.evidence()) {
                if (row.evidenceType() != EvidenceType.RESUME_EXCERPT) {
                    continue; // 用户陈述等无简历锚点（不伪造）
                }
                if (resumeVersion == null) {
                    throw new BusinessException(ApiErrorCode.INTERNAL_ERROR,
                            "摘录证据缺少锚定的简历版本（数据完整性失败，已关闭生成）");
                }
                String content = resumeVersion.content();
                var locator = row.locator();
                boolean verbatim = locator != null
                        && locator.charEnd() <= content.length()
                        && locator.charEnd() - locator.charStart() == row.evidenceText().length()
                        && content.substring(locator.charStart(), locator.charEnd())
                                .equals(row.evidenceText());
                if (!verbatim) {
                    // 数据完整性失败：失败关闭，不伪装成"没有可用事实"
                    throw new BusinessException(ApiErrorCode.INTERNAL_ERROR,
                            "简历摘录证据与原文逐字校验失败（数据完整性，已关闭生成）");
                }
            }
        }
    }

    /**
     * 组装引用快照：<b>唯一输入是组装器的 statedClaimIds</b>（与 content 同源）——
     * 每条事实一条引用（首条 primary 其余 supporting）；占位不在其中。
     * evidenceId 取该事实第一条当前证据（陈述类证据存在但无简历锚点）。
     */
    private List<GenerationClaimRef> buildAndRecordRefs(
            long userId, ApplicationVersion version,
            MaterialContentAssembler.Assembled assembled,
            List<ClaimService.AdmittedFact> orderedFacts) {
        Map<String, ClaimService.AdmittedFact> byClaimId = new LinkedHashMap<>();
        for (ClaimService.AdmittedFact fact : orderedFacts) {
            byClaimId.put(fact.claim().claimId(), fact);
        }
        List<com.jobpilot.application.repository.GenerationClaimRefRepository.NewRef> refs =
                new ArrayList<>();
        int index = 0;
        for (String claimId : assembled.statedClaimIds()) {
            ClaimService.AdmittedFact fact = byClaimId.get(claimId);
            String evidenceId = fact == null || fact.evidence().isEmpty()
                    ? null : fact.evidence().get(0).evidenceId();
            refs.add(new com.jobpilot.application.repository
                    .GenerationClaimRefRepository.NewRef(
                    index, claimId, evidenceId,
                    index == 0
                            ? GenerationClaimRefRole.PRIMARY
                            : GenerationClaimRefRole.SUPPORTING));
            index++;
        }
        // 主键由仓储分配；返回的记录即 content 的引用快照（同源）
        return store.save(userId, version.id(), refs);
    }

    private static String notice() {
        return "材料由规则模板生成（local-template-v1，非大模型）；状态为草稿（drafted），"
                + "非人工批准、非已投递；请人工审核修改后使用。";
    }
}
