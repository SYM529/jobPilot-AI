package com.jobpilot.claim.service;

import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;

import org.springframework.dao.DuplicateKeyException;
import org.springframework.transaction.annotation.Transactional;

import com.jobpilot.claim.audit.ClaimAuditAction;
import com.jobpilot.claim.audit.ClaimAuditLog;
import com.jobpilot.claim.domain.Claim;
import com.jobpilot.claim.domain.ClaimAdmissionPolicy;
import com.jobpilot.claim.domain.ClaimEvidence;
import com.jobpilot.claim.domain.ClaimIdentityStatus;
import com.jobpilot.claim.domain.ClaimIds;
import com.jobpilot.claim.domain.ClaimLocator;
import com.jobpilot.claim.domain.ClaimSourceType;
import com.jobpilot.claim.domain.ClaimType;
import com.jobpilot.claim.domain.ClaimVerificationStatus;
import com.jobpilot.claim.domain.EvidenceType;
import com.jobpilot.claim.domain.StatementSource;
import com.jobpilot.claim.repository.ClaimEvidenceRepository;
import com.jobpilot.claim.repository.ClaimRepository;
import com.jobpilot.common.api.ApiErrorCode;
import com.jobpilot.common.exception.BusinessException;

import java.math.RoundingMode;

/**
 * 事实服务（E.4-D）：提交、查看、确认、拒绝、修改，以及"给匹配用的准入事实"。
 *
 * <h2>三条不可越过的线</h2>
 * <ol>
 *   <li><b>AI 不能自己变 verified</b>：本类没有"自动确认"入口；
 *       所有 {@code needs_review → verified} 都必须由 {@link #confirm} 触发。</li>
 *   <li><b>身份待定的族整族排除</b>：判定在 {@link ClaimAdmissionPolicy}，
 *       本类只是把 {@link ClaimFamilyIdentityRegistry} 的结果喂给它。
 *       {@code pending_identity} 的族连确认动作都拒绝（42204）——
 *       身份没定，确认"这条事实"没有意义。</li>
 *   <li><b>无证据不得 verified</b>：确认前必须有当前有效证据；
 *       用户陈述类事实由确认动作本身生成 {@code user_statement} 证据（同事务）。</li>
 * </ol>
 *
 * <h2>修改 = 新版本（不是 UPDATE）</h2>
 * <p>{@link #modify} 追加一行新版本（versionNo+1、supersedesId 指向旧行、状态回到
 * needs_review），旧行原样保留。这也意味着<b>同一 family 只应消费最新版本</b>——
 * 否则修改后新旧两版会同时进入匹配，既重复计数又引用过期事实。
 * 该"只取最新版本"的判断在 {@link #factsForResumeVersion} 里实现。
 */
public class ClaimService {

    /** 分页上限（防止一次拉全库）。 */
    private static final int MAX_PAGE_SIZE = 100;

    private final ClaimRepository claims;

    private final ClaimEvidenceRepository evidence;

    private final ClaimAuditLog auditLog;

    private final ClaimFamilyIdentityRegistry identityRegistry;

    private final Clock clock;

    public ClaimService(
            ClaimRepository claims,
            ClaimEvidenceRepository evidence,
            ClaimAuditLog auditLog,
            ClaimFamilyIdentityRegistry identityRegistry,
            Clock clock) {
        this.claims = Objects.requireNonNull(claims, "claims 不能为 null");
        this.evidence = Objects.requireNonNull(evidence, "evidence 不能为 null");
        this.auditLog = Objects.requireNonNull(auditLog, "auditLog 不能为 null");
        this.identityRegistry = Objects.requireNonNull(identityRegistry, "identityRegistry 不能为 null");
        this.clock = Objects.requireNonNull(clock, "clock 不能为 null");
    }

    // ------------------------------------------------------------------
    // 读
    // ------------------------------------------------------------------

    /** 分页列表（默认 id 倒序，可按状态过滤）。 */
    public ClaimRepository.Page list(long userId, ClaimVerificationStatus status, int page, int pageSize) {
        return list(userId, status, page, pageSize, null);
    }

    /**
     * 分页列表（E.5-B）：可按<b>简历版本</b>过滤。
     *
     * <p>过滤语义：返回"当前证据锚定在该简历版本"的事实（已被替代的证据不算——
     * 历史证据属于历史追溯，不代表该版本当前支撑的事实）。
     * 同一事实有多条证据时只出现一次；软删除的事实不出现在列表。
     * 分页在内存完成（版本锚定的事实数量与单版本证据同阶，无全表扫描风险）。
     */
    public ClaimRepository.Page list(
            long userId, ClaimVerificationStatus status, int page, int pageSize, Long resumeVersionId) {
        requirePositive(userId, "userId");
        int safePage = Math.max(page, 1);
        int safeSize = Math.min(Math.max(pageSize, 1), MAX_PAGE_SIZE);
        if (resumeVersionId == null) {
            return claims.findByUserId(userId, new ClaimRepository.Query(status, safePage, safeSize));
        }
        requirePositive(resumeVersionId, "resumeVersionId");

        // 同一事实可能有多条证据行：按证据 id 升序去重，只保留首次出现
        Map<String, Claim> unique = new LinkedHashMap<>();
        for (ClaimEvidence row : evidence.findCurrentByResumeVersion(userId, resumeVersionId)) {
            if (unique.containsKey(row.claimId())) {
                continue;
            }
            claims.findByClaimIdAndUserId(row.claimId(), userId)
                    .filter(claim -> claim.deletedAt() == null)
                    .filter(claim -> status == null || claim.verificationStatus() == status)
                    .ifPresent(claim -> unique.put(row.claimId(), claim));
        }
        List<Claim> matched = new ArrayList<>(unique.values());
        matched.sort(java.util.Comparator.comparingLong(Claim::id).reversed());
        int from = Math.min((safePage - 1) * safeSize, matched.size());
        int to = Math.min(from + safeSize, matched.size());
        return new ClaimRepository.Page(matched.subList(from, to), matched.size());
    }

    /**
     * 某事实族的身份状态（E.13：列表/详情需要逐条标注）。
     *
     * <p>只转调端口，不做任何推断：不得根据文本、置信度或调用参数猜身份
     * （claims-verifier L109）。查不到的族返回"已确认"（端口的既有默认语义）。
     */
    public ClaimIdentityStatus identityOf(long userId, String claimFamilyId) {
        requirePositive(userId, "userId");
        return identityRegistry.statusOf(userId, claimFamilyId);
    }

    /**
     * 该用户当前处于<b>身份待定</b>的事实（每族取最新未删除版本，E.13 E13-5）。
     *
     * <p><b>只读、不改状态、不合并族</b>：
     * <ul>
     *   <li>族清单来自 {@link ClaimFamilyIdentityRegistry#pendingFamiliesForUser}，
     *       而不是"把列表逐页拉下来在内存里筛"——后者会随分页给出不完整结果；</li>
     *   <li>每族只取最新一个未删除版本（{@code version_no} 最大），旧版本属于历史，
     *       不在工作区重复出现；</li>
     *   <li>不提供任何"解除待定/确认身份"的动作：那需要正式裁决与数据承载，
     *       本阶段只有只读展示。</li>
     * </ul>
     *
     * @return 按 id 倒序（最近创建的在前）；无待定族时为空列表
     */
    public List<Claim> pendingIdentityClaims(long userId) {
        requirePositive(userId, "userId");
        List<String> families = identityRegistry.pendingFamiliesForUser(userId);
        if (families.isEmpty()) {
            return List.of();
        }
        List<Claim> latest = new ArrayList<>();
        for (String family : families) {
            claims.findByFamily(userId, family).stream()
                    .filter(claim -> claim.deletedAt() == null)
                    .max(Comparator.comparingInt(Claim::versionNo))
                    .ifPresent(latest::add);
        }
        latest.sort(Comparator.comparingLong(Claim::id).reversed());
        return List.copyOf(latest);
    }

    /**
     * 某事实族的当前有效版本（E.20-E）。
     *
     * <p><b>口径</b>与 {@link #pendingIdentityClaims} 取"族内最新"完全一致：
     * {@code findByFamily} → 排除软删除 → 取 {@code versionNo} 最大者。
     *
     * <p><b>只读</b>：不写审计、不改变 {@code verificationStatus}、不触碰证据与族身份。
     * 用途仅限于影响力视图判断"某条材料引用的是当前事实版本还是旧版本"——
     * <b>旧版本引用不等于事实错误</b>，历史材料与历史引用都不可变，此处不做任何处置。
     *
     * @param claimFamilyId 事实族 ID（不是版本级 claimId）
     * @return 族内最新未删除版本；族不存在或全部软删除时为空
     */
    public Optional<Claim> currentOfFamily(long userId, String claimFamilyId) {
        requirePositive(userId, "userId");
        String family = requireText(claimFamilyId);
        return claims.findByFamily(userId, family).stream()
                .filter(claim -> !claim.isDeleted())
                .max(Comparator.comparingInt(Claim::versionNo));
    }

    /** 详情：当前版本 + 同族全部版本 + 全部证据（含已被替代的，用于追溯）。 */
    public ClaimDetail detail(long userId, String claimId) {
        Claim claim = requireClaim(userId, claimId);
        List<Claim> versions = claims.findByFamily(userId, claim.claimFamilyId());
        List<ClaimEvidence> history = evidence.findByClaim(userId, claim.claimId());
        return new ClaimDetail(
                claim,
                versions,
                history,
                identityRegistry.statusOf(userId, claim.claimFamilyId()));
    }

    // ------------------------------------------------------------------
    // 写：提交 / 修改（都进入 needs_review）
    // ------------------------------------------------------------------

    /**
     * 提交一条用户自述（新 family 的 v1）。
     *
     * <p>此时<b>不创建任何证据</b>——设计的 review_queue 流程是
     * 「先入队（无证据）→ 用户确认时才建 user_statement 证据」（DB L294-317）。
     */
    @Transactional(rollbackFor = Exception.class)
    public Claim submitStatement(long userId, SubmitStatement command) {
        requirePositive(userId, "userId");
        Objects.requireNonNull(command, "command 不能为 null");
        String text = requireText(command.claimText());
        String hash = ClaimIds.sha256Hex(text);
        if (claims.existsByTypeAndTextHash(userId, command.claimType(), hash)) {
            // 同用户同类型同文本已存在（UQ6 的业务前置检查；唯一键仍是并发下的最终保障）
            throw new BusinessException(ApiErrorCode.CLAIM_STATE_CONFLICT,
                    "已存在内容完全相同的事实，请直接修改那一条");
        }
        String family = ClaimIds.newFamilyId();
        ClaimRepository.NewClaim row = new ClaimRepository.NewClaim(
                userId, family, ClaimIds.claimId(family, 1), 1,
                command.claimType(), text, hash,
                ClaimSourceType.USER_PROVIDED, ClaimVerificationStatus.NEEDS_REVIEW,
                null, null);
        try {
            return claims.insert(row);
        } catch (DuplicateKeyException ex) {
            throw new BusinessException(ApiErrorCode.CLAIM_STATE_CONFLICT,
                    "已存在内容完全相同的事实，请直接修改那一条", ex);
        }
    }

    /**
     * 修改事实 = 追加新版本（旧版本原样保留）。
     *
     * <p>新版本回到 {@code needs_review}：用户改了字，就等于重新陈述一次，
     * 不能继承"已验证"（否则修改可以把 AI 猜测洗成用户确认）。
     */
    @Transactional(rollbackFor = Exception.class)
    public Claim modify(long userId, String claimId, String newText) {
        requirePositive(userId, "userId");
        Claim current = requireClaim(userId, claimId);
        requireIdentityConfirmed(userId, current.claimFamilyId());
        if (current.isDeleted()) {
            throw new BusinessException(ApiErrorCode.CLAIM_NOT_FOUND, null);
        }
        String text = requireText(newText);
        String hash = ClaimIds.sha256Hex(text);
        if (hash.equals(current.claimTextHash())) {
            throw new BusinessException(ApiErrorCode.CLAIM_STATE_CONFLICT,
                    "新内容与当前版本相同，无需新建版本");
        }
        int nextVersion = claims.nextVersionNo(userId, current.claimFamilyId());
        ClaimRepository.NewClaim row = new ClaimRepository.NewClaim(
                userId,
                current.claimFamilyId(),
                ClaimIds.claimId(current.claimFamilyId(), nextVersion),
                nextVersion,
                current.claimType(),
                text,
                hash,
                ClaimSourceType.USER_PROVIDED,
                ClaimVerificationStatus.NEEDS_REVIEW,
                null,
                current.id());
        auditLog.record(userId, ClaimAuditAction.CLAIM_MODIFY, current.id(),
                snapshot(current), "{\"newVersion\":" + nextVersion + "}");
        try {
            return claims.insert(row);
        } catch (DuplicateKeyException ex) {
            throw new BusinessException(ApiErrorCode.CLAIM_STATE_CONFLICT,
                    "该内容已存在于另一条事实中", ex);
        }
    }

    // ------------------------------------------------------------------
    // 写：AI 抽取候选批量入库（E.5-C）
    // ------------------------------------------------------------------

    /**
     * AI 抽取候选批量入库（E.5-C）：每条候选 = 新 family 的 v1。
     *
     * <p><b>边界</b>（与 {@code submitStatement} 同源、不可越过）：
     * <ul>
     *   <li><b>只能进 needs_review</b>：AI 无权把事实置为 verified——
     *       本方法写死 {@code NEEDS_REVIEW}，没有"直接已确认"的通道；</li>
     *   <li><b>来源固定 AI_EXTRACTED</b>：置信度只描述"抽取结果的可信度"，
     *       不是真实性证明，且用户确认前该事实不参与任何匹配；</li>
     *   <li><b>证据随抽取同事务写入</b>：简历摘录证据（resume_version_id + locator +
     *       逐字 evidenceText）——确认时 {@link #confirm} 才检查证据存在
     *       （AI 类不走"确认动作生成证据"分支）；</li>
     *   <li><b>整批一个事务</b>：任何一条插入失败整体回滚，不留半成品
     *       （不会出现"一半候选有 Claim、一半只有 Evidence"）；</li>
     *   <li><b>去重</b>：同用户同类型同文本已存在 → 跳过该条（不抛错、
     *       不重复建族）；并发下唯一键兜底同样按跳过处理。</li>
     * </ul>
     *
     * <p>身份与准入不变：新 family 未列入 pending 配置即 CONFIRMED；
     * pending_identity 整族排除、D-1 同族最新版本规则由
     * {@link #factsForResumeVersion} 统一裁决，本方法不提供任何绕过。
     *
     * @return 实际创建的事实（去重跳过的候选不出现在结果里）
     */
    @Transactional(rollbackFor = Exception.class)
    public List<CreatedFact> submitExtractedCandidates(long userId, List<ExtractedCandidate> commands) {
        requirePositive(userId, "userId");
        java.util.Objects.requireNonNull(commands, "commands 不能为 null");
        List<CreatedFact> created = new ArrayList<>();
        for (ExtractedCandidate command : commands) {
            java.util.Objects.requireNonNull(command, "command 不能为 null");
            String text = requireText(command.claimText());
            // 先做候选完整性校验，再写库：任何一条不完整，整批在读阶段就失败，
            // 不存在"已写 Claim、证据写入失败"的中间态（数据库事务之外的兜底）
            if (command.evidenceText() == null || command.evidenceText().isBlank()) {
                throw new BusinessException(ApiErrorCode.INVALID_ARGUMENT, "证据文本不能为空白");
            }
            if (command.resumeVersionId() == null || command.resumeVersionId() <= 0) {
                throw new BusinessException(ApiErrorCode.INVALID_ARGUMENT,
                        "摘录证据必须锚定简历版本");
            }
            if (command.locator() == null || !command.locator().matchesLengthOf(command.evidenceText())) {
                throw new BusinessException(ApiErrorCode.INVALID_ARGUMENT,
                        "locator 区间长度与证据文本不一致");
            }
            String hash = ClaimIds.sha256Hex(text);
            if (claims.existsByTypeAndTextHash(userId, command.claimType(), hash)) {
                continue; // 去重：不重复建族，也不算错误
            }
            String family = ClaimIds.newFamilyId();
            ClaimRepository.NewClaim row = new ClaimRepository.NewClaim(
                    userId, family, ClaimIds.claimId(family, 1), 1,
                    command.claimType(), text, hash,
                    ClaimSourceType.AI_EXTRACTED, ClaimVerificationStatus.NEEDS_REVIEW,
                    normalizedConfidence(command.confidence()), null);
            Claim claim;
            try {
                claim = claims.insert(row);
            } catch (DuplicateKeyException ex) {
                // 并发重复：与前置检查语义一致，按跳过处理（不让整批失败）
                continue;
            }
            String evidenceId = ClaimIds.newEvidenceId();
            evidence.insert(new ClaimEvidenceRepository.NewEvidence(
                    userId, claim.claimId(), family,
                    command.resumeVersionId(),
                    evidenceId,
                    EvidenceType.RESUME_EXCERPT,
                    command.evidenceText(),
                    command.locator(),
                    null, null, null, null, null, null,
                    ClaimIds.sha256Hex(command.evidenceText())));
            created.add(new CreatedFact(
                    claim.claimId(), family, command.claimType().dbValue(), text,
                    ClaimVerificationStatus.NEEDS_REVIEW.dbValue(),
                    evidenceId, command.evidenceText(), command.locator()));
        }
        return List.copyOf(created);
    }

    /** 置信度归一：null 透传；小数位超过 3 的四舍五入到 3（DECIMAL 列约束）。 */
    private static java.math.BigDecimal normalizedConfidence(java.math.BigDecimal confidence) {
        if (confidence == null) {
            return null;
        }
        if (confidence.stripTrailingZeros().scale() > 3) {
            return confidence.setScale(3, RoundingMode.HALF_UP);
        }
        return confidence;
    }

    // ------------------------------------------------------------------
    // 写：确认 / 拒绝
    // ------------------------------------------------------------------

    /**
     * 用户确认一条事实。
     *
     * <p>时序严格按设计（DB L304-315）：
     * <pre>
     *   ① 写 action_logs（拿 id）
     *   ② {用户陈述类} 建 user_statement 证据（confirmation_log_id = ① 的 id）
     *      {简历/AI 类} 必须已存在当前证据，否则 42203
     *   ③ 条件更新 needs_review → verified（CAS，0 行即冲突回滚）
     * </pre>
     * 三步同一事务：任何一步失败整体回滚，不会留下"已确认但没证据"或
     * "证据指向不存在的审计行"的中间态。
     */
    @Transactional(rollbackFor = Exception.class)
    public Claim confirm(long userId, String claimId) {
        requirePositive(userId, "userId");
        Claim claim = requireClaim(userId, claimId);
        requireIdentityConfirmed(userId, claim.claimFamilyId());
        if (claim.verificationStatus() != ClaimVerificationStatus.NEEDS_REVIEW) {
            throw new BusinessException(ApiErrorCode.CLAIM_STATE_CONFLICT,
                    "只有待确认（needs_review）的事实可以确认，当前状态："
                            + claim.verificationStatus().dbValue());
        }

        long auditId = auditLog.record(userId, ClaimAuditAction.CLAIM_CONFIRM, claim.id(),
                snapshot(claim), "{\"status\":\"verified\"}");

        if (claim.sourceType() == ClaimSourceType.USER_PROVIDED) {
            // 用户陈述：确认动作本身产生证据（此前 review_queue 阶段没有证据行）
            evidence.insert(new ClaimEvidenceRepository.NewEvidence(
                    userId, claim.claimId(), claim.claimFamilyId(),
                    null,
                    ClaimIds.newEvidenceId(),
                    EvidenceType.USER_STATEMENT,
                    claim.claimText(),
                    null,
                    StatementSource.REVIEW_QUEUE,
                    claim.createdAt(),
                    auditId,
                    null, null, null,
                    ClaimIds.sha256Hex(claim.claimText())));
        } else if (!evidence.hasCurrentEvidence(userId, claim.claimId())) {
            // 简历解析 / AI 抽取：证据必须已经随抽取写入；没有就不能确认
            throw new BusinessException(ApiErrorCode.CLAIM_EVIDENCE_MISSING, null);
        }

        int updated = claims.compareAndSetStatusIfLatestVersion(
                userId, claim.claimId(),
                ClaimVerificationStatus.NEEDS_REVIEW, ClaimVerificationStatus.VERIFIED);
        if (updated != 1) {
            // 并发失败（任一）：别人先确认了；或确认过程中出现了新版本（E.5-E1
            // 版本新鲜度守卫——旧版本不得在过期后成功确认）。抛异常让事务回滚 ① ②
            throw new BusinessException(ApiErrorCode.CLAIM_STATE_CONFLICT, null);
        }
        return requireClaim(userId, claimId);
    }

    /** 用户拒绝一条事实：只改状态，<b>永不创建证据</b>（DB L321）。 */
    @Transactional(rollbackFor = Exception.class)
    public Claim reject(long userId, String claimId) {
        requirePositive(userId, "userId");
        Claim claim = requireClaim(userId, claimId);
        requireIdentityConfirmed(userId, claim.claimFamilyId());
        if (claim.verificationStatus() != ClaimVerificationStatus.NEEDS_REVIEW) {
            throw new BusinessException(ApiErrorCode.CLAIM_STATE_CONFLICT,
                    "只有待确认（needs_review）的事实可以拒绝，当前状态："
                            + claim.verificationStatus().dbValue());
        }
        auditLog.record(userId, ClaimAuditAction.CLAIM_REJECT, claim.id(),
                snapshot(claim), "{\"status\":\"rejected\"}");
        int updated = claims.compareAndSetStatusIfLatestVersion(
                userId, claim.claimId(),
                ClaimVerificationStatus.NEEDS_REVIEW, ClaimVerificationStatus.REJECTED);
        if (updated != 1) {
            // 并发失败（任一）：状态已变；或拒绝过程中出现了新版本（E.5-E1——
            // 新版本创建与拒绝并发时，旧版本不得被复活或覆盖性拒绝）
            throw new BusinessException(ApiErrorCode.CLAIM_STATE_CONFLICT, null);
        }
        return requireClaim(userId, claimId);
    }

    // ------------------------------------------------------------------
    // 匹配用：准入事实
    // ------------------------------------------------------------------

    /**
     * 某简历版本可进入匹配的事实（含其当前有效证据）。
     *
     * <p>四道过滤，缺一不可：
     * <ol>
     *   <li>证据锚定在该简历版本上（{@code resume_version_id}）；</li>
     *   <li>证据未被替代（{@code superseded_by_evidence_id IS NULL}）；</li>
     *   <li>Claim 通过 {@link ClaimAdmissionPolicy}（未删除、verified、family 非身份待定）；</li>
     *   <li><b>同 family 只取最新版本</b>——修改后旧版本仍 verified，
     *       若一并消费会重复计数并引用过期事实。</li>
     * </ol>
     */
    /**
     * 某简历版本可进入匹配的事实（含其当前有效证据）。
     *
     * <p>证据有两个来源，<b>合并后统一裁决</b>：
     * <ol>
     *   <li><b>版本锚定</b>：证据 {@code resume_version_id} = 该版本（简历摘录类）；</li>
     *   <li><b>用户陈述</b>：用户在事实库里自己确认的陈述（不锚定简历）——
     *       它属于"这个人确认过的事实"，随本人参与任何一次匹配（E.5-A 闭环的前提：
     *       否则手动事实永远无法进入匹配）。</li>
     * </ol>
     *
     * <p>之后是四道统一过滤，缺一不可：
     * <ol>
     *   <li>证据未被替代（{@code superseded_by_evidence_id IS NULL}）；</li>
     *   <li>Claim 通过 {@link ClaimAdmissionPolicy}（未删除、verified、family 非身份待定）；</li>
     *   <li><b>同 family 只取最新版本</b>（D-1 批准方案 A）：最新版本不是 verified 时，
     *       <b>不允许回退消费旧版本</b>——宁可这一族暂时缺席，也不消费过期事实；</li>
     *   <li>该版本至少有一条当前证据。</li>
     * </ol>
     */
    public List<AdmittedFact> factsForResumeVersion(long userId, long resumeVersionId) {
        requirePositive(userId, "userId");
        requirePositive(resumeVersionId, "resumeVersionId");

        List<ClaimEvidence> allCurrent = new ArrayList<>();
        allCurrent.addAll(evidence.findCurrentByResumeVersion(userId, resumeVersionId));
        allCurrent.addAll(evidence.findCurrentByType(userId, EvidenceType.USER_STATEMENT));
        return admitFacts(userId, allCurrent);
    }

    /**
     * 生成用可用事实（E.6-B1-a）：D-1/D-2/pending 裁决与
     * {@link #factsForResumeVersion} 完全同源（共享 {@link #admitFacts}），
     * 生成模块不得另写一套身份/状态判断。
     *
     * <p>区别仅在证据收集入口：{@code resumeVersionId} 为 null（申请未绑定简历）
     * 时不取版本锚定证据，仅用户陈述画像（D-2）参与——陈述不伪造简历锚点。
     */
    public List<AdmittedFact> factsForGeneration(long userId, Long resumeVersionId) {
        requirePositive(userId, "userId");
        List<ClaimEvidence> allCurrent = new ArrayList<>();
        if (resumeVersionId != null) {
            requirePositive(resumeVersionId, "resumeVersionId");
            allCurrent.addAll(evidence.findCurrentByResumeVersion(userId, resumeVersionId));
        }
        allCurrent.addAll(evidence.findCurrentByType(userId, EvidenceType.USER_STATEMENT));
        return admitFacts(userId, allCurrent);
    }

    /**
     * 准入裁决（{@code factsForResumeVersion} 与 {@code factsForGeneration} 共享，
     * E.6-B1-a 从原方法原样提取，语义零变更）。
     *
     * <p>四道过滤，缺一不可：
     * <ol>
     *   <li>证据未被替代；</li>
     *   <li>{@link ClaimAdmissionPolicy}（未删除、verified、family 非身份待定）；</li>
     *   <li>D-1 方案 A：同族只取最新版本，最新未 verified 整族缺席，不回退；</li>
     *   <li>该版本至少有一条当前证据。</li>
     * </ol>
     */
    private List<AdmittedFact> admitFacts(long userId, List<ClaimEvidence> allCurrent) {
        if (allCurrent.isEmpty()) {
            return List.of();
        }

        Map<String, List<ClaimEvidence>> evidenceByClaim = new LinkedHashMap<>();
        for (ClaimEvidence row : allCurrent) {
            evidenceByClaim.computeIfAbsent(row.claimId(), key -> new ArrayList<>()).add(row);
        }

        List<Claim> loaded = claims.findByClaimIds(userId, evidenceByClaim.keySet());
        // D-1 判定必须看到全族版本：新版本可能还没有证据行（needs_review / 无证据），
        // 若只看"有证据的行"，会把旧 verified 版本误当成最新版本而回退消费。
        Set<String> families = new LinkedHashSet<>();
        for (Claim claim : loaded) {
            families.add(claim.claimFamilyId());
        }
        Map<String, Integer> latestVersionByFamily = new HashMap<>();
        for (String familyId : families) {
            int latest = claims.nextVersionNo(userId, familyId) - 1;
            latestVersionByFamily.put(familyId, latest);
        }

        List<AdmittedFact> admitted = new ArrayList<>();
        for (Claim claim : loaded) {
            ClaimIdentityStatus identity =
                    identityRegistry.statusOf(userId, claim.claimFamilyId());
            if (!ClaimAdmissionPolicy.admissible(claim, identity)) {
                continue;
            }
            // D-1 方案 A：只消费同族最新版本；最新版本未 verified → 整族缺席，不回退
            Integer latest = latestVersionByFamily.get(claim.claimFamilyId());
            if (latest == null || claim.versionNo() < latest) {
                continue;
            }
            List<ClaimEvidence> factEvidence = evidenceByClaim.getOrDefault(claim.claimId(), List.of());
            if (factEvidence.isEmpty()) {
                continue;
            }
            admitted.add(new AdmittedFact(claim, List.copyOf(factEvidence)));
        }
        return List.copyOf(admitted);
    }

    // ------------------------------------------------------------------
    // 内部
    // ------------------------------------------------------------------

    private Claim requireClaim(long userId, String claimId) {
        String id = requireText(claimId);
        return claims.findByClaimIdAndUserId(id, userId)
                .orElseThrow(() -> new BusinessException(ApiErrorCode.CLAIM_NOT_FOUND, null));
    }

    private void requireIdentityConfirmed(long userId, String claimFamilyId) {
        ClaimIdentityStatus identity = identityRegistry.statusOf(userId, claimFamilyId);
        if (!identity.allowsNormalConsumption()) {
            throw new BusinessException(ApiErrorCode.CLAIM_IDENTITY_PENDING, null);
        }
    }

    private static String requireText(String value) {
        if (value == null || value.isBlank()) {
            throw new BusinessException(ApiErrorCode.INVALID_ARGUMENT, "文本不能为空白");
        }
        return value;
    }

    private static String snapshot(Claim claim) {
        // 只放标识与状态，不放 claim_text 正文（审计表长期保留，不应复制敏感正文）
        return "{\"claimId\":\"" + claim.claimId()
                + "\",\"familyId\":\"" + claim.claimFamilyId()
                + "\",\"versionNo\":" + claim.versionNo()
                + ",\"status\":\"" + claim.verificationStatus().dbValue() + "\"}";
    }

    private static void requirePositive(long value, String field) {
        if (value <= 0) {
            throw new IllegalArgumentException(field + " 必须为正整数");
        }
    }

    /** 详情视图。 */
    public record ClaimDetail(
            Claim claim,
            List<Claim> versions,
            List<ClaimEvidence> evidence,
            ClaimIdentityStatus identity) {
    }

    /**
     * 某简历版本锚定的事实 + 该版本的当前证据（E.12 / E12-5）。
     *
     * <p><b>与 {@link #list} 的区别</b>：列表只给事实本身且带分页上限；
     * 这里给"事实 + 它在该版本上的证据体"，供简历版本详情页直接展示
     * 页码/段落/字符区间并回到原文核对。数据源完全相同
     * （{@code evidence.findCurrentByResumeVersion}），<b>没有第二套准入判断</b>。
     *
     * @param identity 该 family 的身份状态；{@code pending_identity} 必须由调用方
     *                 显式标注（不得显示成"已验证事实"）
     */
    public record AnchoredClaim(
            Claim claim,
            List<ClaimEvidence> evidence,
            ClaimIdentityStatus identity) {

        /** 身份待定：这类事实不参与验证/匹配/生成，页面必须区分展示。 */
        public boolean pendingIdentity() {
            return identity == ClaimIdentityStatus.PENDING_IDENTITY;
        }
    }

    /**
     * 按 Claim 版本 ID 批量取"事实 + 当前证据"（E.15 / E15-6 材料引用追溯）。
     *
     * <p><b>用途</b>：材料版本的引用快照只保存 {@code claimId / evidenceId}；
     * 要展示事实原文与证据定位，必须再读事实层。这里一次性批量读取，
     * 避免"每条引用一次查询"的 N+1。
     *
     * <p><b>只读、不改状态</b>：不写审计、不改变 verificationStatus、不合并族。
     * <ul>
     *   <li>软删除的 Claim <b>不返回</b>（调用方据此标记"引用已不可读"，不伪造内容）；</li>
     *   <li>证据只取<b>当前有效</b>（未被替代）；已被替代的历史证据不在其中，
     *       调用方须如实标记"该证据已被替代/不可用"；</li>
     *   <li>身份状态随每条事实返回（{@code pending_identity} 的族不参与生成，
     *       但历史材料可能引用过它们——展示时必须标出来）。</li>
     * </ul>
     *
     * @param claimIds Claim 版本级业务 ID（去重后查询；空集合直接返回空列表）
     */
    public List<TraceItem> claimTrace(long userId, java.util.Collection<String> claimIds) {
        requirePositive(userId, "userId");
        if (claimIds == null || claimIds.isEmpty()) {
            return List.of();
        }
        List<String> ids = claimIds.stream()
                .filter(Objects::nonNull)
                .filter(id -> !id.isBlank())
                .distinct()
                .toList();
        if (ids.isEmpty()) {
            return List.of();
        }
        Map<String, List<ClaimEvidence>> evidenceByClaim = new LinkedHashMap<>();
        for (ClaimEvidence row : evidence.findCurrentByClaimIds(userId, ids)) {
            evidenceByClaim.computeIfAbsent(row.claimId(), key -> new ArrayList<>()).add(row);
        }
        List<TraceItem> items = new ArrayList<>();
        for (Claim claim : claims.findByClaimIds(userId, ids)) {
            if (claim.deletedAt() != null) {
                continue;
            }
            items.add(new TraceItem(claim,
                    List.copyOf(evidenceByClaim.getOrDefault(claim.claimId(), List.of())),
                    identityRegistry.statusOf(userId, claim.claimFamilyId())));
        }
        return List.copyOf(items);
    }

    /**
     * 批量追溯项：一条事实版本 + 其当前证据 + 身份状态（E.15）。
     *
     * @param identity 身份状态；{@code pending_identity} 表示该族不参与生成/匹配，
     *                 但历史材料可能引用过它——展示时必须标注，不得当作正常已验证事实
     */
    public record TraceItem(
            Claim claim,
            List<ClaimEvidence> evidence,
            ClaimIdentityStatus identity) {

        public boolean pendingIdentity() {
            return identity == ClaimIdentityStatus.PENDING_IDENTITY;
        }
    }

    /**
     * 某简历版本当前支撑的事实（含该版本证据）。
     *
     * <p>过滤语义与 {@link #list(long, ClaimVerificationStatus, int, int, Long)} 的
     * {@code resumeVersionId} 分支<b>完全一致</b>：只看当前有效证据（未替代）、
     * 排除软删除事实；区别仅在于把证据体一并返回，且不分页（单版本事实数量与
     * 单版本证据同阶）。
     *
     * <p>按 {@code Claim.id} 倒序（与事实库列表一致），保证同一份数据在
     * 不同页面上的顺序可预期。
     */
    public List<AnchoredClaim> claimsForResumeVersion(long userId, long resumeVersionId) {
        requirePositive(userId, "userId");
        requirePositive(resumeVersionId, "resumeVersionId");

        // 同一事实可能有多条证据行：按 claimId 归组，保持证据的原始追加序
        Map<String, List<ClaimEvidence>> evidenceByClaim = new LinkedHashMap<>();
        for (ClaimEvidence row : evidence.findCurrentByResumeVersion(userId, resumeVersionId)) {
            evidenceByClaim.computeIfAbsent(row.claimId(), key -> new ArrayList<>()).add(row);
        }

        List<AnchoredClaim> anchored = new ArrayList<>(evidenceByClaim.size());
        for (Map.Entry<String, List<ClaimEvidence>> entry : evidenceByClaim.entrySet()) {
            claims.findByClaimIdAndUserId(entry.getKey(), userId)
                    .filter(claim -> claim.deletedAt() == null)
                    .ifPresent(claim -> anchored.add(new AnchoredClaim(
                            claim,
                            List.copyOf(entry.getValue()),
                            identityRegistry.statusOf(userId, claim.claimFamilyId()))));
        }
        anchored.sort(Comparator.comparingLong((AnchoredClaim item) -> item.claim().id()).reversed());
        return List.copyOf(anchored);
    }

    /** 准入后的事实（匹配用）。 */
    public record AdmittedFact(Claim claim, List<ClaimEvidence> evidence) {
    }

    /** 提交自述的命令。 */
    public record SubmitStatement(ClaimType claimType, String claimText) {
    }

    /**
     * AI 抽取候选命令（E.5-C）。
     *
     * @param claimType        事实类别（已由校验层解析为合法枚举）
     * @param claimText        候选事实文本
     * @param confidence       抽取置信度（可空；规则抽取器不提供）
     * @param resumeVersionId  证据锚定的简历版本（摘录证据必填）
     * @param evidenceText     原文证据（必须逐字，已由校验层核验）
     * @param locator          原文定位四要素（page 可空，char 区间必真）
     */
    public record ExtractedCandidate(
            ClaimType claimType,
            String claimText,
            java.math.BigDecimal confidence,
            Long resumeVersionId,
            String evidenceText,
            ClaimLocator locator) {
    }

    /** 实际创建的候选事实（含证据定位，供任务摘要与前端审核）。 */
    public record CreatedFact(
            String claimId,
            String claimFamilyId,
            String claimType,
            String claimText,
            String verificationStatus,
            String evidenceId,
            String evidenceText,
            ClaimLocator locator) {
    }

    /** 便捷：当前时间（供上层测试对齐）。 */
    public Instant now() {
        return clock.instant();
    }

    /** 可选读取（不抛 404），供内部判定使用。 */
    public Optional<Claim> find(long userId, String claimId) {
        return claims.findByClaimIdAndUserId(claimId, userId);
    }

    /** 去重检查（同用户同类型同文本）。 */
    public boolean isDuplicate(long userId, ClaimType type, String text) {
        return claims.existsByTypeAndTextHash(userId, type, ClaimIds.sha256Hex(text));
    }

    /** 供测试与上层复用的 ID 生成入口。 */
    public static String newFamilyId() {
        return ClaimIds.newFamilyId();
    }
}
