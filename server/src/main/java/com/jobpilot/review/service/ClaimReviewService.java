package com.jobpilot.review.service;

import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.Objects;
import java.util.Optional;

import com.jobpilot.application.domain.Application;
import com.jobpilot.application.domain.ApplicationVersion;
import com.jobpilot.application.domain.GenerationClaimRef;
import com.jobpilot.application.repository.ApplicationMaterialRepository;
import com.jobpilot.application.repository.ApplicationRepository;
import com.jobpilot.claim.domain.Claim;
import com.jobpilot.claim.service.ClaimService;
import com.jobpilot.common.api.ApiErrorCode;
import com.jobpilot.common.exception.BusinessException;
import com.jobpilot.review.domain.ClaimReviewRecord;
import com.jobpilot.review.domain.ClaimReviewStatus;
import com.jobpilot.review.domain.ClaimReviewTask;
import com.jobpilot.review.repository.ClaimReviewRepository;

/**
 * 人工复核服务（E.20-F）。
 *
 * <h2>它做什么</h2>
 * <p>把"某份材料的某个版本引用了某条事实的某个版本"变成一条可追踪的人工复核任务，
 * 并记录每次人工结论。<b>只读事实与材料，只写复核记录</b>。
 *
 * <h2>它绝不做什么（硬边界）</h2>
 * <ul>
 *   <li>不修改 {@code application_versions} 的正文或 {@code content_hash}；</li>
 *   <li>不生成/重新生成材料，不增删 {@code generation_claim_refs}；</li>
 *   <li>不改变 {@code approvals}（不撤销、不作废、不消费）；</li>
 *   <li>不改变 {@code applications.status}，不投递、不发送任何消息。</li>
 * </ul>
 * <p>{@code needs_update} 只是"人认为材料该改了"；{@code reviewed} 只是"人看过了"。
 * 两者都不代表系统动了材料。
 *
 * <h2>为什么不信任前端传来的 ID</h2>
 * <p>创建任务时逐项回查：事实版本必须属于当前用户、必须属于声明的族、申请必须属于当前用户、
 * 材料版本必须属于该申请、且该版本的引用快照里确实有一条指向这个事实版本。
 * 任何一项不成立都不建任务——避免凭客户端参数凭空造出"影响关系"。
 */
public class ClaimReviewService {

    /** 并发提交时的最大重试次数（revision 被其他请求推进时重读重试）。 */
    private static final int MAX_SUBMIT_ATTEMPTS = 3;

    private final ClaimReviewRepository reviews;

    private final ApplicationRepository applications;

    private final ApplicationMaterialRepository materials;

    private final ClaimService claims;

    private final Clock clock;

    public ClaimReviewService(
            ClaimReviewRepository reviews,
            ApplicationRepository applications,
            ApplicationMaterialRepository materials,
            ClaimService claims,
            Clock clock) {
        this.reviews = Objects.requireNonNull(reviews, "reviews 不能为 null");
        this.applications = Objects.requireNonNull(applications, "applications 不能为 null");
        this.materials = Objects.requireNonNull(materials, "materials 不能为 null");
        this.claims = Objects.requireNonNull(claims, "claims 不能为 null");
        this.clock = Objects.requireNonNull(clock, "clock 不能为 null");
    }

    /**
     * 发起一条人工复核任务。
     *
     * @throws BusinessException 40001 参数/关系不成立；40407 事实不存在；40409 申请不存在；
     *                           40410 材料版本不存在；40912 已有待复核任务
     */
    public ClaimReviewTask create(long userId, CreateCommand command) {
        requirePositive(userId, "userId");
        Objects.requireNonNull(command, "command 不能为 null");
        String familyId = requireBusinessId(command.claimFamilyId(), "claimFamilyId");
        String claimId = requireBusinessId(command.claimId(), "claimId");
        requirePositive(command.applicationId(), "applicationId");
        requirePositive(command.applicationVersionId(), "applicationVersionId");

        // 1) 事实版本必须属于当前用户，且确实属于声明的事实族
        List<ClaimService.TraceItem> traced = claims.claimTrace(userId, List.of(claimId));
        if (traced.isEmpty()) {
            throw new BusinessException(ApiErrorCode.CLAIM_NOT_FOUND, null);
        }
        Claim claim = traced.get(0).claim();
        if (!claim.claimFamilyId().equals(familyId)) {
            throw new BusinessException(ApiErrorCode.INVALID_ARGUMENT,
                    "claimId 不属于声明的事实族，拒绝创建复核任务");
        }

        // 2) 申请必须属于当前用户（跨用户统一 40409，不泄露存在性）
        Application application = applications.findByIdAndUserId(command.applicationId(), userId)
                .orElseThrow(() -> new BusinessException(
                        ApiErrorCode.APPLICATION_NOT_FOUND, null));

        // 3) 材料版本必须属于该申请（仓储按 userId + applicationId 校验，不存在抛 40410）
        ApplicationVersion version = materials.findVersion(
                userId, application.id(), command.applicationVersionId());

        // 4) 影响关系必须真实存在：该版本的引用快照里要有这个事实版本
        List<GenerationClaimRef> refs = materials.findRefs(userId, version.id());
        boolean cited = refs.stream().anyMatch(ref -> ref.claimId().equals(claimId));
        if (!cited) {
            throw new BusinessException(ApiErrorCode.INVALID_ARGUMENT,
                    "该材料版本并未引用这条事实版本，拒绝创建复核任务");
        }

        Instant now = clock.instant();
        ClaimReviewTask task = new ClaimReviewTask(0, userId, familyId, claimId,
                claim.versionNo(), application.id(), version.id(), version.versionNo(),
                ClaimReviewStatus.PENDING, null, null, null, 0, now, now);
        return reviews.insert(task);
    }

    /** 分页查询当前用户的复核任务；{@code status} 为 null 表示全部。 */
    public Page list(long userId, ClaimReviewStatus status, int page, int pageSize) {
        requirePositive(userId, "userId");
        int safePage = Math.max(page, 1);
        int safeSize = Math.min(Math.max(pageSize, 1), 100);
        return new Page(reviews.findByUserId(userId, status, safePage, safeSize),
                reviews.countByUserId(userId, status), safePage, safeSize);
    }

    /** 任务详情 + 全部历史记录（跨用户 40412）。 */
    public TaskDetail detail(long userId, long taskId) {
        requirePositive(userId, "userId");
        requirePositive(taskId, "taskId");
        ClaimReviewTask task = reviews.findByIdAndUserId(taskId, userId)
                .orElseThrow(() -> new BusinessException(ApiErrorCode.CLAIM_REVIEW_NOT_FOUND, null));
        // E.20-H-R 检查项 A：族最新版本必须来自服务端权威口径 currentOfFamily()
        // （排除软删除），前端不得用 detail.versions 的 max(versionNo) 推断——
        // findByFamily 返回含软删行，max 可能与当前版本不一致。
        Integer familyLatestVersionNo = claims
                .currentOfFamily(userId, task.claimFamilyId())
                .map(Claim::versionNo).orElse(null);
        return new TaskDetail(task, reviews.findRecords(userId, taskId), familyLatestVersionNo);
    }

    /**
     * 提交人工复核结论。
     *
     * <p><b>重复提交的语义</b>：每次提交都追加一条历史记录并把任务 revision +1，
     * 历史不覆盖；因此"先标需更新、处理后再标已复核"是两条可追溯的记录，而不是改写。
     *
     * <p><b>并发</b>：使用 revision 乐观锁，冲突时重读重试（最多 3 次），
     * 仍冲突则返回 40906（既有的"状态已变更，请刷新重试"）。
     *
     * @param status 只能 {@code reviewed} 或 {@code needs_update}
     */
    public TaskDetail submit(long userId, long taskId, ClaimReviewStatus status, String note) {
        requirePositive(userId, "userId");
        requirePositive(taskId, "taskId");
        Objects.requireNonNull(status, "status 不能为 null");
        if (status.isOpen()) {
            throw new BusinessException(ApiErrorCode.INVALID_ARGUMENT,
                    "pending 不是复核结论，请提交 reviewed 或 needs_update");
        }
        String normalizedNote = normalizeNote(note);

        for (int attempt = 1; attempt <= MAX_SUBMIT_ATTEMPTS; attempt++) {
            ClaimReviewTask current = reviews.findByIdAndUserId(taskId, userId)
                    .orElseThrow(() -> new BusinessException(
                            ApiErrorCode.CLAIM_REVIEW_NOT_FOUND, null));
            Instant now = clock.instant();
            ClaimReviewTask updated = current.withSubmission(status, normalizedNote, userId, now);
            // E.20-F-S：record.revision 由服务端从任务当前 revision 推导（提交后值），
            // 不接受调用方指定；仓储会校验 revision == expectedRevision+1。
            int nextRevision = current.revision() + 1;
            ClaimReviewRecord record = new ClaimReviewRecord(0, current.id(), userId, status,
                    nextRevision, normalizedNote, userId, now);
            Optional<ClaimReviewRecord> appended = reviews.submit(updated, current.revision(), record);
            if (appended.isPresent()) {
                return new TaskDetail(updated, reviews.findRecords(userId, taskId),
                        claims.currentOfFamily(userId, updated.claimFamilyId())
                                .map(Claim::versionNo).orElse(null));
            }
        }
        throw new BusinessException(ApiErrorCode.CLAIM_STATE_CONFLICT,
                "复核任务已被其他请求更新，请刷新后重试");
    }

    /** 某事实族下当前用户的复核任务计数（供影响面概览）。 */
    public FamilyReviewCounts countsForFamily(long userId, String claimFamilyId) {
        requirePositive(userId, "userId");
        String family = requireBusinessId(claimFamilyId, "claimFamilyId");
        return new FamilyReviewCounts(
                reviews.countByUserIdAndClaimFamily(userId, family, ClaimReviewStatus.PENDING),
                reviews.countByUserIdAndClaimFamily(userId, family, ClaimReviewStatus.REVIEWED),
                reviews.countByUserIdAndClaimFamily(userId, family, ClaimReviewStatus.NEEDS_UPDATE));
    }

    private static String normalizeNote(String note) {
        if (note == null) {
            return null;
        }
        String trimmed = note.strip();
        if (trimmed.isEmpty()) {
            return null;
        }
        if (trimmed.length() > ClaimReviewTask.MAX_NOTE_LENGTH) {
            throw new BusinessException(ApiErrorCode.INVALID_ARGUMENT,
                    "复核说明不得超过 " + ClaimReviewTask.MAX_NOTE_LENGTH + " 字");
        }
        return trimmed;
    }

    private static String requireBusinessId(String value, String field) {
        if (value == null || value.isBlank()) {
            throw new BusinessException(ApiErrorCode.INVALID_ARGUMENT, field + " 不能为空白");
        }
        return value;
    }

    private static void requirePositive(long value, String field) {
        if (value <= 0) {
            throw new BusinessException(ApiErrorCode.INVALID_ARGUMENT, field + " 必须为正整数");
        }
    }

    /** 创建参数。 */
    public record CreateCommand(
            String claimFamilyId, String claimId, long applicationId, long applicationVersionId) {
    }

    /** 分页结果。 */
    public record Page(List<ClaimReviewTask> items, long total, int page, int pageSize) {
    }

    /** 任务详情 + 历史。 */
    /**
     * 任务详情 + 历史 + 族最新版本（服务端权威口径）。
     *
     * @param familyLatestVersionNo {@code currentOfFamily()} 的实时结果（排除软删）；
     *                              族不存在或全部软删为 null——前端只展示，不做推断
     */
    public record TaskDetail(ClaimReviewTask task, List<ClaimReviewRecord> records,
            Integer familyLatestVersionNo) {
    }

    /** 某事实族的复核计数。 */
    public record FamilyReviewCounts(long pending, long reviewed, long needsUpdate) {
    }
}
