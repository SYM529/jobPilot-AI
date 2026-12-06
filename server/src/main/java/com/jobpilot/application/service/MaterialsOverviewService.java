package com.jobpilot.application.service;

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

import com.jobpilot.application.domain.Application;
import com.jobpilot.application.domain.ApplicationStatus;
import com.jobpilot.application.domain.ApplicationVersion;
import com.jobpilot.application.domain.ApplicationVersionKind;
import com.jobpilot.application.domain.GenerationClaimRef;
import com.jobpilot.application.repository.ApplicationMaterialRepository;
import com.jobpilot.application.repository.ApplicationRepository;
import com.jobpilot.approval.domain.Approval;
import com.jobpilot.approval.domain.ApprovalStatus;
import com.jobpilot.approval.repository.ApprovalRepository;
import com.jobpilot.claim.domain.Claim;
import com.jobpilot.claim.domain.ClaimEvidence;
import com.jobpilot.claim.domain.ClaimLocator;
import com.jobpilot.claim.service.ClaimService;
import com.jobpilot.common.api.ApiErrorCode;
import com.jobpilot.common.exception.BusinessException;
import com.jobpilot.job.domain.Job;
import com.jobpilot.job.repository.JobRepository;

/**
 * 求职材料工作区只读聚合服务（E.15 / E15-2、E15-4、E15-6）。
 *
 * <h2>为什么是"只读聚合"而不是改写业务</h2>
 * <p>材料生成、版本追加、版本上限（42211）、父行锁（N-7）、审批 content_hash
 * 与单次消费（E.10-C）全部已验收，本类<b>不写任何状态、不新增表、不改业务规则</b>，
 * 只把已有仓储里分散的数据拼成前端需要的三个视图：
 * <ol>
 *   <li>{@link #overview}：申请列表补"职位名称 / 公司 / 各材料类型当前版本号 /
 *       当前版本审批状态 / 最近版本时间"；审批<b>一次性读</b>、版本按申请读并去重、职位名缓存；</li>
 *   <li>{@link #currentVersions}：<b>服务端当前版本指针</b>——前端不得再按最大
 *       versionNo 自行推断（E15-4），口径与 {@code ApprovalService.approve} 的 42210 判定一致；</li>
 *   <li>{@link #trace}：把"该版本自己的引用快照"与事实层/证据层合并，
 *       用于展示事实原文、验证状态、来源类型与证据定位；历史材料读历史引用，
 *       <b>绝不</b>拿当前 Claim 集合替代（E15-6）。</li>
 * </ol>
 *
 * <h2>租户隔离</h2>
 * <p>userId 一律来自服务端认证上下文；所有仓储调用都带 userId 参数。
 * 职位名查不到返回 {@code null}（不编造）、审批不存在返回 {@code null}（不伪装成已批准）。
 *
 * <h2>持久化状态如实声明</h2>
 * <p>版本与引用在 {@code app.persistence.mode=memory} 下承载于进程内存，审批同理；
 * 服务重启后历史不可用。聚合只是读取，不改变、也不掩饰这一事实。
 */
public class MaterialsOverviewService {

    private final ApplicationRepository applications;

    private final JobRepository jobs;

    private final ApplicationMaterialRepository store;

    private final ApprovalRepository approvals;

    private final ClaimService claimService;

    private final Clock clock;

    public MaterialsOverviewService(
            ApplicationRepository applications,
            JobRepository jobs,
            ApplicationMaterialRepository store,
            ApprovalRepository approvals,
            ClaimService claimService,
            Clock clock) {
        this.applications = Objects.requireNonNull(applications, "applications 不能为 null");
        this.jobs = Objects.requireNonNull(jobs, "jobs 不能为 null");
        this.store = Objects.requireNonNull(store, "store 不能为 null");
        this.approvals = Objects.requireNonNull(approvals, "approvals 不能为 null");
        this.claimService = Objects.requireNonNull(claimService, "claimService 不能为 null");
        this.clock = Objects.requireNonNull(clock, "clock 不能为 null");
    }

    // ------------------------------------------------------------------
    // E15-2：列表维度
    // ------------------------------------------------------------------

    /**
     * 材料工作区概览（只读；与 {@code GET /applications} 同一分页口径）。
     *
     * <p><b>查询次数</b>：审批 1 次（{@code findByUserId} 后按版本 id 建索引），
     * 每个申请 1 次版本读取，每个不重复的 jobId 1 次职位读取；不引入新表、
     * 不做 N+1 的"每条引用一次查询"。
     */
    public List<MaterialOverview> overview(
            long userId, ApplicationStatus status, int page, int pageSize) {
        ApplicationRepository.Page result = applications.findByUserId(userId,
                new ApplicationRepository.Query(status, Math.max(page, 1),
                        Math.min(Math.max(pageSize, 1), 100)));

        // 审批一次性读；按 applicationVersionId 建索引，取每个版本最新一条（列表新→旧）
        Map<Long, Approval> approvalByVersion = new HashMap<>();
        for (Approval approval : approvals.findByUserId(userId)) {
            approvalByVersion.putIfAbsent(approval.applicationVersionId(), approval);
        }
        Map<Long, Job> jobCache = new HashMap<>();
        Instant now = clock.instant();

        List<MaterialOverview> items = new ArrayList<>();
        for (Application application : result.items()) {
            List<ApplicationVersion> versions = store.findVersions(userId, application.id());
            Job job = jobCache.computeIfAbsent(application.jobId(),
                    id -> jobs.findByIdAndUserId(id, userId).orElse(null));
            items.add(new MaterialOverview(
                    application.id(), application.jobId(),
                    job == null ? null : job.title(),
                    job == null ? null : job.company(),
                    application.resumeVersionId(),
                    application.status().dbValue(), application.source().dbValue(),
                    application.createdAt().toString(), application.updatedAt().toString(),
                    latestVersionAt(versions),
                    application.appliedAt() == null ? null : application.appliedAt().toString(),
                    application.completionSource() == null
                            ? null : application.completionSource().dbValue(),
                    materialStates(userId, application.id(), versions, approvalByVersion, now)));
        }
        return List.copyOf(items);
    }

    /** 每个有版本的 kind 一条状态；当前版本由仓储 {@code findCurrent} 给定，不在前端推断。 */
    private List<MaterialKindState> materialStates(
            long userId, long applicationId, List<ApplicationVersion> versions,
            Map<Long, Approval> approvalByVersion, Instant now) {
        Set<ApplicationVersionKind> kinds = new LinkedHashSet<>();
        // findVersions 为新→旧；用 LinkedHashSet 保留出现顺序（与既有列表口径一致）
        for (ApplicationVersion version : versions) {
            kinds.add(version.kind());
        }
        List<MaterialKindState> states = new ArrayList<>();
        for (ApplicationVersionKind kind : kinds) {
            Optional<ApplicationVersion> current = store.findCurrent(userId, applicationId, kind);
            if (current.isEmpty()) {
                continue;
            }
            ApplicationVersion currentVersion = current.get();
            int count = 0;
            for (ApplicationVersion version : versions) {
                if (version.kind() == kind) {
                    count++;
                }
            }
            Approval approval = approvalByVersion.get(currentVersion.id());
            states.add(new MaterialKindState(
                    kind.dbValue(), currentVersion.id(), currentVersion.versionNo(),
                    currentVersion.cause().dbValue(), currentVersion.generator(),
                    currentVersion.createdAt().toString(), count,
                    approval == null ? null : approval.status().dbValue(),
                    approvalExpired(approval, now),
                    approval == null ? null : approval.id()));
        }
        return List.copyOf(states);
    }

    /**
     * "已过期"是<b>展示派生信号</b>，不是新增数据库状态：仅当审批仍为 APPROVED、
     * 未消费、且 {@code expiresAt} 已过时为 true。VOIDED / CONSUMED 不标过期，
     * 真实状态仍以 {@code approvalStatus} 原样下发。
     */
    private boolean approvalExpired(Approval approval, Instant now) {
        return approval != null
                && approval.status() == ApprovalStatus.APPROVED
                && approval.consumedAt() == null
                && !approval.consumableAt(now);
    }

    private String latestVersionAt(List<ApplicationVersion> versions) {
        return versions.stream()
                .map(ApplicationVersion::createdAt)
                .max(Comparator.naturalOrder())
                .map(Instant::toString)
                .orElse(null);
    }

    // ------------------------------------------------------------------
    // E15-4：服务端当前版本指针
    // ------------------------------------------------------------------

    /**
     * 某申请各材料类型的当前版本指针（只读）。
     *
     * <p><b>口径</b>：直接调用仓储端口 {@link ApplicationMaterialRepository#findCurrent}
     * （JDBC 实现为同 kind 内最大 version_no 的权威读），与
     * {@code ApprovalService.approve} 判定"非当前版本 42210"用的是同一语义。
     * 前端只消费这里下发的 {@code versionId}，不得自行按最大 versionNo 推断。
     */
    public List<CurrentVersionPointer> currentVersions(long userId, long applicationId) {
        requireApplication(userId, applicationId);
        List<CurrentVersionPointer> pointers = new ArrayList<>();
        for (ApplicationVersionKind kind : ApplicationVersionKind.values()) {
            store.findCurrent(userId, applicationId, kind)
                    .ifPresent(version -> pointers.add(new CurrentVersionPointer(
                            kind.dbValue(), version.id(), version.versionNo())));
        }
        return List.copyOf(pointers);
    }

    // ------------------------------------------------------------------
    // E15-6：材料版本的事实 / 证据追溯
    // ------------------------------------------------------------------

    /**
     * 某材料版本的引用追溯（只读）。
     *
     * <p><b>历史隔离</b>：引用取自 {@code store.findRefs(userId, versionId)}
     * ——版本保存时一次性定格的快照，不随后续 Claim 修改漂移；事实内容按
     * 快照里的<b>版本级 claimId</b> 读取（Claim 版本不可变，因此原文不会串版）。
     *
     * <p><b>不伪造</b>：事实不存在/软删除 → {@code claimReadable=false} 并给出原因；
     * 快照指定的证据已不在当前有效证据中（被替代/删除）→ 如实标记，
     * 不拿别的证据冒充，也不猜测定位失败原因（前端按需再调 E.13 定位接口拿真实原因）。
     */
    public MaterialTrace trace(long userId, long applicationId, long versionId) {
        requireApplication(userId, applicationId);
        ApplicationVersion version = store.findVersion(userId, applicationId, versionId);
        List<GenerationClaimRef> refs = store.findRefs(userId, versionId);
        boolean current = store.findCurrent(userId, applicationId, version.kind())
                .map(row -> row.id() == versionId)
                .orElse(false);

        List<String> claimIds = refs.stream()
                .map(GenerationClaimRef::claimId)
                .distinct()
                .toList();
        Map<String, ClaimService.TraceItem> byClaim = new LinkedHashMap<>();
        for (ClaimService.TraceItem item : claimService.claimTrace(userId, claimIds)) {
            byClaim.put(item.claim().claimId(), item);
        }

        List<TraceEntry> entries = new ArrayList<>();
        for (GenerationClaimRef ref : refs) {
            ClaimService.TraceItem item = byClaim.get(ref.claimId());
            if (item == null) {
                entries.add(new TraceEntry(
                        ref.bulletIndex(), ref.claimId(), ref.evidenceId(), ref.role().dbValue(),
                        false, null, null, null, null, null, null, false, List.of(),
                        "引用的事实版本已不存在或已被删除，无法读取原文（不伪造内容）"));
                continue;
            }
            Claim claim = item.claim();
            List<ClaimEvidence> selected;
            String note = null;
            if (ref.evidenceId() == null) {
                // 陈述类证据无锚点：展示该事实当前有效证据，明示"无证据锚点"
                selected = item.evidence();
                if (selected.isEmpty()) {
                    note = "引用未指定证据锚点，且该事实当前没有有效证据";
                }
            } else {
                Optional<ClaimEvidence> matched = item.evidence().stream()
                        .filter(row -> row.evidenceId().equals(ref.evidenceId()))
                        .findFirst();
                if (matched.isPresent()) {
                    selected = List.of(matched.get());
                } else {
                    selected = List.of();
                    note = "引用快照中的证据已不在当前有效证据中（可能已被替代或删除），不伪造定位";
                }
            }
            List<TraceEvidence> evidence = selected.stream()
                    .map(row -> traceEvidence(row, ref.evidenceId()))
                    .toList();
            entries.add(new TraceEntry(
                    ref.bulletIndex(), ref.claimId(), ref.evidenceId(), ref.role().dbValue(),
                    true, claim.claimFamilyId(), claim.versionNo(), claim.claimText(),
                    claim.verificationStatus().dbValue(), claim.sourceType().dbValue(),
                    item.identity().apiValue(), item.pendingIdentity(), evidence, note));
        }
        return new MaterialTrace(applicationId, versionId, version.versionNo(),
                version.kind().dbValue(), current, List.copyOf(entries));
    }

    // ------------------------------------------------------------------
    // E.20-A：版本对比（只读；不写状态、不改版本、不触碰审批）
    // ------------------------------------------------------------------

    /** 差分明细单次返回的行数上限（超出部分不返回，但统计仍按全量计算）。 */
    public static final int MAX_DIFF_LINES = 1000;

    /**
     * 两个材料版本的差异（正文行级 + 引用集合）。
     *
     * <p><b>为什么需要它</b>：审批绑定 {@code content_hash}，用户在被要求批准 v3 之前，
     * 必须能看清"v3 相对上一版改了什么"。此前只能逐版本打开正文自行比对，
     * 既容易漏看，也无法回答"引用的事实换了没有"。
     *
     * <p><b>基准版本解析</b>：
     * <ul>
     *   <li>显式传入 {@code baseVersionId} → 用它（仍走 {@code userId} 校验）；</li>
     *   <li>未传 → 取同 {@code kind} 中 {@code versionNo = target.versionNo - 1} 的版本；</li>
     *   <li>找不到 → {@code base = null}，返回"无可对比基准"，<b>不</b>把整篇正文当作新增。</li>
     * </ul>
     *
     * <p><b>拒绝的两种情况</b>（均为既有 {@code INVALID_ARGUMENT}，不新增业务错误码）：
     * 与自身对比；跨材料类型对比（{@code resume} vs {@code cover} 的行号与引用不可比）。
     *
     * <p><b>租户隔离</b>：先校验申请归属（跨用户 404 40409），版本读取再由仓储按
     * {@code userId + applicationId} 二次校验（不存在 40410）。
     */
    public MaterialDiff diff(long userId, long applicationId, long versionId, Long baseVersionId) {
        requireApplication(userId, applicationId);
        ApplicationVersion target = store.findVersion(userId, applicationId, versionId);
        ApplicationVersion base = baseVersionId == null
                ? previousVersionOfSameKind(userId, applicationId, target)
                : store.findVersion(userId, applicationId, baseVersionId);

        if (base != null && base.id() == target.id()) {
            throw new BusinessException(ApiErrorCode.INVALID_ARGUMENT, "基准版本不能是目标版本自身");
        }
        if (base != null && base.kind() != target.kind()) {
            throw new BusinessException(ApiErrorCode.INVALID_ARGUMENT,
                    "只能对比同一材料类型的版本："
                            + base.kind().dbValue() + " ≠ " + target.kind().dbValue());
        }

        if (base == null) {
            return new MaterialDiff(applicationId, target.kind().dbValue(), null,
                    diffPointer(target), false, false, 0, 0, 0, false, List.of(),
                    List.of(), List.of(), List.of(), false,
                    "该材料类型没有更早的版本，无可对比的基准");
        }

        MaterialVersionDiffEngine.Result content =
                MaterialVersionDiffEngine.diff(base.content(), target.content());

        List<String> baseClaims = claimIds(store.findRefs(userId, base.id()));
        List<String> targetClaims = claimIds(store.findRefs(userId, target.id()));
        List<String> addedClaimIds = new ArrayList<>();
        List<String> removedClaimIds = new ArrayList<>();
        List<String> keptClaimIds = new ArrayList<>();
        for (String claimId : targetClaims) {
            if (baseClaims.contains(claimId)) {
                keptClaimIds.add(claimId);
            } else {
                addedClaimIds.add(claimId);
            }
        }
        for (String claimId : baseClaims) {
            if (!targetClaims.contains(claimId)) {
                removedClaimIds.add(claimId);
            }
        }

        List<MaterialVersionDiffEngine.DiffLine> all = content.lines();
        boolean truncated = all.size() > MAX_DIFF_LINES;
        List<DiffLineView> lines = (truncated ? all.subList(0, MAX_DIFF_LINES) : all).stream()
                .map(line -> new DiffLineView(line.type().apiValue(),
                        line.baseLineNo(), line.targetLineNo(), line.text()))
                .toList();

        boolean hashEqual = base.contentHash().equals(target.contentHash());
        String note = truncated
                ? "差分行数超过 " + MAX_DIFF_LINES + " 行，仅返回前 " + MAX_DIFF_LINES
                        + " 行；统计数字仍按全量计算"
                : null;
        return new MaterialDiff(applicationId, target.kind().dbValue(),
                diffPointer(base), diffPointer(target),
                !hashEqual, hashEqual,
                content.addedLines(), content.removedLines(), content.unchangedLines(),
                truncated, lines,
                List.copyOf(addedClaimIds), List.copyOf(removedClaimIds), List.copyOf(keptClaimIds),
                !addedClaimIds.isEmpty() || !removedClaimIds.isEmpty(), note);
    }

    /** 同 kind 中 versionNo 恰为 target - 1 的版本；没有则 null（首个版本）。 */
    private ApplicationVersion previousVersionOfSameKind(
            long userId, long applicationId, ApplicationVersion target) {
        if (target.versionNo() <= 1) {
            return null;
        }
        for (ApplicationVersion candidate : store.findVersions(userId, applicationId)) {
            if (candidate.kind() == target.kind()
                    && candidate.versionNo() == target.versionNo() - 1) {
                return candidate;
            }
        }
        return null;
    }

    /** 引用快照中的 claimId（去重、保持首次出现顺序）。 */
    private static List<String> claimIds(List<GenerationClaimRef> refs) {
        LinkedHashSet<String> ordered = new LinkedHashSet<>();
        for (GenerationClaimRef ref : refs) {
            ordered.add(ref.claimId());
        }
        return List.copyOf(ordered);
    }

    private static DiffVersion diffPointer(ApplicationVersion version) {
        return new DiffVersion(version.id(), version.versionNo(), version.kind().dbValue(),
                version.cause().dbValue(), version.generator(),
                version.contentHash(), version.createdAt().toString());
    }

    // ------------------------------------------------------------------
    // E.20-C：事实影响面（反向引用索引，只读）
    // ------------------------------------------------------------------

    /** 反向索引最多扫描的申请分页数（每页 100）；超出则如实标注结果被截断。 */
    public static final int MAX_USAGE_SCAN_PAGES = 50;

    /**
     * 某条事实被哪些材料引用过（影响面）。
     *
     * <h2>为什么需要它</h2>
     * <p>引用关系目前只有<b>前向</b>索引：给定材料版本能查出它引用了哪些事实（{@code trace}）。
     * 但用户在"改一条事实"之前真正关心的是反向问题——<b>这条事实已经被谁用过</b>。
     * 没有这个视图时，用户改完才发现某份已批准材料引用的旧版本内容与新表述不一致，
     * 事前无法评估影响范围。
     *
     * <h2>口径（必须如实声明的三点）</h2>
     * <ol>
     *   <li><b>按"事实族"匹配，不是按 claimId 字面相等</b>：引用快照里存的是引用那一刻的
     *       版本级 {@code claimId}；同一族的不同版本各有自己的 claimId。若只比字符串，
     *       材料里引用的旧版本会被漏掉——那恰好是影响面最需要覆盖的部分；</li>
     *   <li><b>引用已不可读时不计入归属</b>：事实被软删除后 {@code claimTrace} 不返回它，
     *       这些引用无法判定属于哪一族，单独计入 {@code unreadableRefCount}，
     *       <b>不猜测</b>归属、也不丢弃不报；</li>
     *   <li><b>只读</b>：不写审计、不改引用、不触碰审批。它是索引视图，不是维护动作。</li>
     * </ol>
     *
     * <p><b>租户隔离</b>：目标事实用 {@code claimTrace(userId, ...)} 解析（跨用户等于不存在 → 40407）；
     * 申请、版本、引用、职位全部按 {@code userId} 读取。
     *
     * @param claimId Claim 版本级业务 ID（族内任一版本皆可，返回整族的引用情况）
     * @throws BusinessException 事实不存在/不属于当前用户/已软删除 → 40407
     */
    public ClaimUsageReport claimUsages(long userId, String claimId) {
        if (claimId == null || claimId.isBlank()) {
            throw new BusinessException(ApiErrorCode.INVALID_ARGUMENT, "claimId 不能为空白");
        }
        List<ClaimService.TraceItem> target = claimService.claimTrace(userId, List.of(claimId));
        if (target.isEmpty()) {
            throw new BusinessException(ApiErrorCode.CLAIM_NOT_FOUND, null);
        }
        Claim targetClaim = target.get(0).claim();
        String familyId = targetClaim.claimFamilyId();

        // 1) 枚举该用户全部申请 → 版本 → 引用（前向索引已有，反向在这里聚合）
        List<Application> scanned = new ArrayList<>();
        boolean scanTruncated = false;
        for (int page = 1; ; page++) {
            if (page > MAX_USAGE_SCAN_PAGES) {
                scanTruncated = true;
                break;
            }
            ApplicationRepository.Page chunk = applications.findByUserId(
                    userId, new ApplicationRepository.Query(null, page, 100));
            scanned.addAll(chunk.items());
            if (chunk.items().size() < 100) {
                break;
            }
        }

        List<RefHit> hits = new ArrayList<>();
        java.util.Set<String> seenClaimIds = new LinkedHashSet<>();
        for (Application application : scanned) {
            for (ApplicationVersion version : store.findVersions(userId, application.id())) {
                for (GenerationClaimRef ref : store.findRefs(userId, version.id())) {
                    hits.add(new RefHit(application, version, ref));
                    seenClaimIds.add(ref.claimId());
                }
            }
        }

        // 2) 一次性解析这些 claimId 的族归属与版本号（不在循环里逐条查，避免 N+1）
        Map<String, Claim> claimById = new HashMap<>();
        for (ClaimService.TraceItem item : claimService.claimTrace(userId, seenClaimIds)) {
            claimById.put(item.claim().claimId(), item.claim());
        }
        // E.20-E：族当前版本。用于把"引用当前事实版本"与"仍引用旧事实版本"分开。
        // 取不到（族已全部软删除等）时退回目标版本，不臆造一个"当前版本"。
        Claim familyCurrent = claimService.currentOfFamily(userId, familyId).orElse(targetClaim);
        String familyCurrentClaimId = familyCurrent.claimId();

        Map<Long, Job> jobCache = new HashMap<>();
        Map<String, Long> currentVersionIdByKind = new HashMap<>();
        // E.20-D：审批状态一次读入，按 applicationVersionId 建索引（与 overview 同口径：
        // 只取每个版本最新一条），不逐行查审批、不靠版本新旧推断状态
        Map<Long, Approval> approvalByVersion = new HashMap<>();
        for (Approval approval : approvals.findByUserId(userId)) {
            approvalByVersion.putIfAbsent(approval.applicationVersionId(), approval);
        }
        Instant now = clock.instant();
        java.util.Set<Long> applicationIds = new java.util.LinkedHashSet<>();
        java.util.Set<Long> versionIds = new java.util.LinkedHashSet<>();
        List<ClaimUsage> usages = new ArrayList<>();
        int unreadableRefCount = 0;
        int currentVersionUsages = 0;
        int approvedUsages = 0;
        int currentClaimVersionUsages = 0;

        for (RefHit hit : hits) {
            Claim refClaim = claimById.get(hit.ref().claimId());
            if (refClaim == null) {
                unreadableRefCount++;
                continue;
            }
            if (!familyId.equals(refClaim.claimFamilyId())) {
                continue;
            }
            // 引用指向的是族当前版本，还是族内某个旧版本（旧版本引用不代表事实错误）
            boolean referencesCurrentClaimVersion =
                    hit.ref().claimId().equals(familyCurrentClaimId);
            if (referencesCurrentClaimVersion) {
                currentClaimVersionUsages++;
            }
            String kindKey = hit.application().id() + "#" + hit.version().kind().dbValue();
            Long currentId = currentVersionIdByKind.computeIfAbsent(kindKey, key ->
                    store.findCurrent(userId, hit.application().id(), hit.version().kind())
                            .map(ApplicationVersion::id).orElse(null));
            boolean current = currentId != null && currentId == hit.version().id();
            if (current) {
                currentVersionUsages++;
            }
            Approval approval = approvalByVersion.get(hit.version().id());
            boolean approved = approval != null && approval.status() == ApprovalStatus.APPROVED;
            if (approved) {
                approvedUsages++;
            }
            Job job = jobCache.computeIfAbsent(hit.application().jobId(),
                    id -> jobs.findByIdAndUserId(id, userId).orElse(null));
            applicationIds.add(hit.application().id());
            versionIds.add(hit.version().id());
            usages.add(new ClaimUsage(
                    hit.application().id(),
                    job == null ? null : job.title(),
                    job == null ? null : job.company(),
                    hit.version().id(), hit.version().versionNo(),
                    hit.version().kind().dbValue(), current,
                    approval == null ? null : approval.status().dbValue(),
                    approval != null && approvalExpired(approval, now),
                    hit.ref().claimId(), refClaim.versionNo(),
                    referencesCurrentClaimVersion,
                    hit.ref().role().dbValue(), hit.ref().bulletIndex(),
                    hit.version().createdAt().toString()));
        }

        usages.sort(Comparator
                .comparingLong(ClaimUsage::applicationId)
                .thenComparing(Comparator.comparingInt(ClaimUsage::versionNo).reversed())
                .thenComparing(Comparator.comparingInt(ClaimUsage::claimVersionNo).reversed()));

        int historicalUsages = usages.size() - currentVersionUsages;
        int staleClaimVersionUsages = usages.size() - currentClaimVersionUsages;
        List<String> notes = new ArrayList<>();
        if (usages.isEmpty() && unreadableRefCount == 0) {
            notes.add("该事实还没有被任何材料引用；此时修改它不会影响已生成的材料");
        }
        if (staleClaimVersionUsages > 0) {
            notes.add("有 " + staleClaimVersionUsages + " 条引用仍指向该事实的旧版本（当前版本为 v"
                    + familyCurrent.versionNo() + "）：旧版本引用不代表事实错误，"
                    + "历史材料与引用快照都不可变，系统不会自动改写，是否需要重新生成由你判断");
        }
        if (approvedUsages > 0) {
            notes.add("有 " + approvedUsages + " 条引用落在已批准的材料版本上："
                    + "已批准材料保留批准时的正文与 content_hash，本次修改不会改动它，"
                    + "但新事实与已批准内容之间会出现差异，需要你自行判断是否重新生成并重新审批");
        }
        if (historicalUsages > 0) {
            notes.add("有 " + historicalUsages + " 条引用落在历史材料版本上：历史版本不可变，引用关系原样保留");
        }
        if (unreadableRefCount > 0) {
            notes.add(unreadableRefCount + " 条引用的目标事实版本已不可读（可能已删除），"
                    + "无法判定归属，因此未计入本结果");
        }
        if (scanTruncated) {
            notes.add("申请数量超过 " + MAX_USAGE_SCAN_PAGES + " 页，结果只覆盖前 "
                    + MAX_USAGE_SCAN_PAGES + " 页；可能遗漏更早的引用");
        }

        return new ClaimUsageReport(
                targetClaim.claimId(), familyId, targetClaim.versionNo(), targetClaim.claimText(),
                target.get(0).pendingIdentity(),
                familyCurrentClaimId, familyCurrent.versionNo(),
                usages.size(), versionIds.size(), applicationIds.size(), currentVersionUsages,
                currentClaimVersionUsages, staleClaimVersionUsages,
                approvedUsages, historicalUsages,
                unreadableRefCount, List.copyOf(usages),
                notes.isEmpty() ? null : String.join("；", notes));
    }

    /** 反向扫描过程中的一条命中（申请 + 版本 + 引用行）。 */
    private record RefHit(Application application, ApplicationVersion version, GenerationClaimRef ref) {
    }

    private TraceEvidence traceEvidence(ClaimEvidence row, String snapshotEvidenceId) {
        ClaimLocator locator = row.locator();
        return new TraceEvidence(
                row.evidenceId(), row.evidenceType().dbValue(), row.evidenceText(),
                locator == null ? null : locator.page(),
                locator == null ? null : locator.paragraph(),
                locator == null ? null : locator.charStart(),
                locator == null ? null : locator.charEnd(),
                row.resumeVersionId(), row.docPage(),
                row.statementSource() == null ? null : row.statementSource().dbValue(),
                snapshotEvidenceId != null && snapshotEvidenceId.equals(row.evidenceId()));
    }

    private Application requireApplication(long userId, long applicationId) {
        return applications.findByIdAndUserId(applicationId, userId)
                .orElseThrow(() -> new BusinessException(ApiErrorCode.APPLICATION_NOT_FOUND, null));
    }

    // ------------------------------------------------------------------
    // 只读视图（全部为加性 DTO，不改任何既有响应契约）
    // ------------------------------------------------------------------

    /**
     * 材料工作区列表项。职位名/公司取不到时为 null（前端如实显示"职位 #id"，不编造）。
     *
     * <p>E.16 加性字段（加性变更，既有消费者不受影响）：
     * {@code appliedAt} 为用户自述投递时间（真实列值；null = 未记录投递）；
     * {@code completionSource} 为 {@code user_reported / platform_verified}，
     * null = 来源未记录，前端不得推断为平台验证。
     */
    public record MaterialOverview(
            long applicationId, long jobId, String jobTitle, String company,
            Long resumeVersionId, String status, String source,
            String createdAt, String updatedAt, String latestVersionAt,
            String appliedAt, String completionSource,
            List<MaterialKindState> materials) {
    }

    /**
     * 某材料类型的当前状态。
     *
     * @param approvalStatus  当前版本对应审批的真实状态 {@code approved/voided/consumed}；
     *                        {@code null} = 尚无审批（不伪装成"草稿"状态）
     * @param approvalExpired 展示派生信号：APPROVED 且已过期（不改数据库状态枚举）
     */
    public record MaterialKindState(
            String kind, long currentVersionId, int currentVersionNo,
            String cause, String generator, String createdAt, int versionCount,
            String approvalStatus, boolean approvalExpired, Long approvalId) {
    }

    /** 服务端当前版本指针（E15-4：前端不得自行推断）。 */
    public record CurrentVersionPointer(String kind, long versionId, int versionNo) {
    }

    /** 某版本的追溯结果。 */
    public record MaterialTrace(
            long applicationId, long versionId, int versionNo, String kind,
            boolean current, List<TraceEntry> items) {
    }

    /**
     * 单条引用追溯。
     *
     * @param claimReadable   事实版本是否可读（软删除/不存在为 false）
     * @param identityStatus  {@code confirmed} / {@code pending_identity}（apiValue）
     * @param pendingIdentity 身份待定：历史材料可能引用过它，展示时必须标注，
     *                        不得当作正常已验证事实
     * @param note            不可读 / 证据已替代的如实原因（前端不猜测、不伪造）
     */
    public record TraceEntry(
            int bulletIndex, String claimId, String evidenceId, String role,
            boolean claimReadable,
            String claimFamilyId, Integer claimVersionNo, String claimText,
            String verificationStatus, String claimSourceType,
            String identityStatus, boolean pendingIdentity,
            List<TraceEvidence> evidence, String note) {
    }

    /**
     * 证据定位（四要素均可为 null：陈述类/证明材料无 locator；paragraph 1-based 且可空）。
     * 简历名称/版本标题不在此重复拼装——前端按需调用 E.13
     * {@code GET /api/v1/claims/evidence/{id}/location} 获取真实上下文与高亮。
     */
    public record TraceEvidence(
            String evidenceId, String evidenceType, String evidenceText,
            Integer page, Integer paragraph, Integer charStart, Integer charEnd,
            Long resumeVersionId, Integer docPage, String statementSource,
            boolean matchesSnapshot) {
    }

    /**
     * 两个版本的差异（E.20-A，只读加性视图）。
     *
     * @param base            基准版本；{@code null} = 没有更早的同类型版本（note 说明原因）
     * @param contentChanged  以 {@code content_hash} 为准（哈希权威，行差分只是展示）；
     *                        base 为 null 时恒 false——没有基准不等于"内容变了"
     * @param linesTruncated  明细是否被截断（统计字段不受影响）
     * @param referencesChanged 引用集合是否发生变化（新增或移除任一即 true）
     * @param note            如实说明：无基准 / 明细被截断；正常对比为 null
     */
    public record MaterialDiff(
            long applicationId, String kind,
            DiffVersion base, DiffVersion target,
            boolean contentChanged, boolean contentHashEqual,
            int addedLines, int removedLines, int unchangedLines,
            boolean linesTruncated, List<DiffLineView> lines,
            List<String> addedClaimIds, List<String> removedClaimIds, List<String> keptClaimIds,
            boolean referencesChanged, String note) {
    }

    /** 参与对比的版本指针（不含正文，正文只在差分行里出现）。 */
    public record DiffVersion(
            long versionId, int versionNo, String kind, String cause,
            String generator, String contentHash, String createdAt) {
    }

    /** 差分行：{@code type ∈ unchanged/added/removed}；行号 1-based，不适用侧为 null。 */
    public record DiffLineView(
            String type, Integer baseLineNo, Integer targetLineNo, String text) {
    }

    /**
     * 事实影响面（E.20-C / E.20-D / E.20-E，只读）。
     *
     * <p><b>两个"当前版本"维度不能混用</b>：
     * {@code currentVersionUsages} 说的是<b>材料</b>版本是否当前；
     * {@code currentClaimVersionUsages} 说的是引用指向<b>事实</b>版本是否当前。
     * 同一条引用可能"材料是当前版本，但引用的是旧事实版本"——这正是需要复核的那一类。
     *
     * @param pendingIdentity 该族身份待定：它不参与匹配/生成，但历史材料可能引用过，
     *                        展示时必须标注，不得当作正常已验证事实
     * @param familyCurrentClaimId 该族当前有效版本的 claimId（取值见 {@code ClaimService.currentOfFamily}）
     * @param familyCurrentVersionNo 该族当前有效版本的 versionNo
     * @param totalUsages     引用行数（同一条事实在同一版本里可能被多次引用）
     * @param currentVersionUsages 落在"当前<b>材料</b>版本"上的引用数
     * @param currentClaimVersionUsages E.20-E：引用指向"当前<b>事实</b>版本"的条数
     * @param staleClaimVersionUsages   E.20-E：仍指向该事实旧版本的条数（不等于错误，需人工判断）
     * @param approvedUsages  E.20-D：落在<b>已批准</b>材料版本上的引用数（审批状态取自真实审批记录）
     * @param historicalUsages E.20-D：落在历史（非当前）材料版本上的引用数
     * @param unreadableRefCount   指向已不可读事实版本的引用数（无法判定归属，未计入 usages）
     * @param note            无引用 / 旧事实版本引用 / 已批准风险 / 历史引用 / 不可读引用 / 结果截断的如实说明
     */
    public record ClaimUsageReport(
            String claimId, String claimFamilyId, int claimVersionNo, String claimText,
            boolean pendingIdentity,
            String familyCurrentClaimId, int familyCurrentVersionNo,
            int totalUsages, int versionCount, int applicationCount, int currentVersionUsages,
            int currentClaimVersionUsages, int staleClaimVersionUsages,
            int approvedUsages, int historicalUsages,
            int unreadableRefCount, List<ClaimUsage> usages, String note) {
    }

    /**
     * 一条引用（哪份材料的哪个版本、引用了事实的哪个版本、第几条、什么角色）。
     *
     * @param jobTitle 职位名；查不到为 null（前端显示"职位 #id"，不编造）
     * @param currentVersion 是否为该 (申请, 材料类型) 的当前版本
     * @param approvalStatus 该材料版本对应审批的真实状态 {@code approved/voided/consumed}；
     *                       {@code null} = 尚无审批（不伪装成"已批准"，也不靠版本新旧推断）
     * @param claimId         引用快照里记录的事实<b>版本级</b> ID（引用当时定格）
     * @param claimVersionNo  该事实版本的 versionNo
     * @param referencesCurrentClaimVersion 该引用是否指向事实族当前版本
     */
    public record ClaimUsage(
            long applicationId, String jobTitle, String company,
            long versionId, int versionNo, String kind, boolean currentVersion,
            String approvalStatus, boolean approvalExpired,
            String claimId, int claimVersionNo, boolean referencesCurrentClaimVersion,
            String role, int bulletIndex, String versionCreatedAt) {
    }
}
