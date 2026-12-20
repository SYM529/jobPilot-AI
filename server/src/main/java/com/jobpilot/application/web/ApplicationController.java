package com.jobpilot.application.web;

import java.util.List;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import com.jobpilot.application.domain.ApplicationVersion;
import com.jobpilot.application.domain.ApplicationVersionKind;
import com.jobpilot.application.domain.GenerationClaimRef;
import com.jobpilot.application.service.ApplicationService;
import com.jobpilot.application.service.MaterialGenerationService;
import com.jobpilot.common.api.ApiErrorCode;
import com.jobpilot.common.api.ApiResponse;
import com.jobpilot.common.exception.BusinessException;
import com.jobpilot.common.web.RequestIdFilter;
import com.jobpilot.user.service.CurrentUserProvider;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;

/**
 * 申请端点（E.6-A）。
 *
 * <ul>
 *   <li>{@code POST /api/v1/applications} → 创建（职位/简历版本/匹配一致性校验 +
 *       UQ(user_id, job_id) + 首个材料版本）；</li>
 *   <li>{@code GET  /api/v1/applications} → 分页列表；</li>
 *   <li>{@code GET  /api/v1/applications/{applicationId}} → 详情；</li>
 *   <li>{@code GET  .../versions} → 版本历史（只读）；</li>
 *   <li>{@code GET  .../versions/{versionId}} → 单版本；</li>
 *   <li>{@code PUT  .../content} → 编辑材料 = 追加新版本；</li>
 *   <li>{@code GET  .../generation-refs} → 引用快照（历史不可变）；</li>
 *   <li>{@code POST .../generation-refs} → 记录引用快照（E.6-B 生成流程预留，
 *       D-1/D-2 全量校验；一次性定格）。</li>
 * </ul>
 *
 * <p><b>安全</b>：userId 只来自 {@link CurrentUserProvider}；跨用户统一 404。
 * <b>审批边界</b>：本阶段不提供任何状态推进端点（审批/执行分离，见 E.6-B）。
 */
@RestController
@RequestMapping("/api/v1/applications")
public class ApplicationController {

    private final ApplicationService applicationService;

    private final com.jobpilot.application.service.MaterialGenerationService generationService;

    private final CurrentUserProvider currentUserProvider;

    /** 当前存储模式（如实下发给前端，避免 UI 在 JDBC 模式仍宣称"内存、重启丢失"）。 */
    private final String persistenceMode;

    public ApplicationController(
            ApplicationService applicationService,
            com.jobpilot.application.service.MaterialGenerationService generationService,
            CurrentUserProvider currentUserProvider,
            @Value("${app.persistence.mode:memory}") String persistenceMode) {
        this.applicationService = applicationService;
        this.generationService = generationService;
        this.currentUserProvider = currentUserProvider;
        this.persistenceMode = persistenceMode;
    }

    /** 创建申请。 */
    @PostMapping
    public ResponseEntity<ApiResponse<ApplicationView>> create(
            @Valid @RequestBody CreateApplicationRequest request,
            HttpServletRequest httpRequest) {
        long userId = currentUserProvider.requireCurrentUserId();
        validateOptionalIds(request.resumeVersionId(), request.jobMatchId());
        if (request.kind() != null) {
            parseKind(request.kind());
        }
        ApplicationService.CreatedApplication created = applicationService.create(userId,
                new ApplicationService.CreateCommand(
                        request.jobId(), request.resumeVersionId(), request.jobMatchId(),
                        request.content(), request.notes()));
        return ResponseEntity.status(HttpStatus.CREATED).body(ApiResponse.ok(
                ApplicationView.from(created.application(),
                        List.of(created.firstVersion()), null, persistenceMode),
                RequestIdFilter.currentRequestId(httpRequest)));
    }

    /** 分页列表。 */
    @GetMapping
    public ApiResponse<List<ApplicationSummary>> list(
            @RequestParam(name = "page", defaultValue = "1") int page,
            @RequestParam(name = "pageSize", defaultValue = "20") int pageSize,
            @RequestParam(name = "status", required = false) String status,
            HttpServletRequest httpRequest) {
        long userId = currentUserProvider.requireCurrentUserId();
        var statusFilter = status == null || status.isBlank()
                ? null
                : com.jobpilot.application.domain.ApplicationStatus.fromDbValue(status);
        var result = applicationService.list(userId, statusFilter, page, pageSize);
        List<ApplicationSummary> items = result.items().stream()
                .map(application -> new ApplicationSummary(
                        application.id(), application.jobId(), application.resumeVersionId(),
                        application.status().dbValue(), application.source().dbValue(),
                        application.createdAt().toString(), application.updatedAt().toString()))
                .toList();
        return ApiResponse.ok(items, RequestIdFilter.currentRequestId(httpRequest));
    }

    /** 详情。 */
    @GetMapping("/{applicationId}")
    public ApiResponse<ApplicationView> detail(
            @PathVariable("applicationId") long applicationId, HttpServletRequest httpRequest) {
        long userId = currentUserProvider.requireCurrentUserId();
        ApplicationService.ApplicationDetail detail =
                applicationService.detail(userId, applicationId);
        return ApiResponse.ok(
                ApplicationView.from(detail, persistenceMode),
                RequestIdFilter.currentRequestId(httpRequest));
    }

    /** 版本历史（只读）。 */
    @GetMapping("/{applicationId}/versions")
    public ApiResponse<List<VersionView>> versions(
            @PathVariable("applicationId") long applicationId, HttpServletRequest httpRequest) {
        long userId = currentUserProvider.requireCurrentUserId();
        return ApiResponse.ok(
                applicationService.versions(userId, applicationId).stream()
                        .map(VersionView::from).toList(),
                RequestIdFilter.currentRequestId(httpRequest));
    }

    /** 单版本详情。 */
    @GetMapping("/{applicationId}/versions/{versionId}")
    public ApiResponse<VersionView> versionDetail(
            @PathVariable("applicationId") long applicationId,
            @PathVariable("versionId") long versionId, HttpServletRequest httpRequest) {
        long userId = currentUserProvider.requireCurrentUserId();
        return ApiResponse.ok(
                VersionView.from(applicationService.version(userId, applicationId, versionId)),
                RequestIdFilter.currentRequestId(httpRequest));
    }

    /** 编辑材料 = 追加新版本。 */
    @PutMapping("/{applicationId}/content")
    public ApiResponse<VersionView> editContent(
            @PathVariable("applicationId") long applicationId,
            @Valid @RequestBody EditContentRequest request, HttpServletRequest httpRequest) {
        long userId = currentUserProvider.requireCurrentUserId();
        ApplicationVersionKind kind = parseKind(request.kind());
        ApplicationVersion version = applicationService.editContent(userId, applicationId,
                new ApplicationService.EditCommand(kind, request.content()));
        return ApiResponse.ok(VersionView.from(version),
                RequestIdFilter.currentRequestId(httpRequest));
    }

    /** 引用快照（只读；无引用 = 尚未追溯内容）。 */
    @GetMapping("/{applicationId}/generation-refs")
    public ApiResponse<List<GenerationRefView>> generationRefs(
            @PathVariable("applicationId") long applicationId,
            @RequestParam(name = "versionId") Long versionId, HttpServletRequest httpRequest) {
        long userId = currentUserProvider.requireCurrentUserId();
        if (versionId == null || versionId <= 0) {
            throw new BusinessException(ApiErrorCode.INVALID_ARGUMENT, "versionId 必须为正整数");
        }
        List<GenerationClaimRef> refs = applicationService.refs(userId, applicationId, versionId);
        return ApiResponse.ok(
                refs.stream().map(GenerationRefView::from).toList(),
                RequestIdFilter.currentRequestId(httpRequest));
    }

    /** 记录引用快照（E.6-B 生成流程预留；一次性定格）。 */
    @PostMapping("/{applicationId}/generation-refs")
    public ApiResponse<List<GenerationRefView>> recordGenerationRefs(
            @PathVariable("applicationId") long applicationId,
            @Valid @RequestBody RecordGenerationRefsRequest request,
            HttpServletRequest httpRequest) {
        long userId = currentUserProvider.requireCurrentUserId();
        List<GenerationClaimRef> refs = applicationService.recordRefs(
                userId, applicationId, request.versionId(),
                request.refs().stream()
                        .map(item -> new ApplicationService.RefCommand(
                                item.bulletIndex(), item.claimId(), item.evidenceId(),
                                item.role()))
                        .toList());
        return ApiResponse.ok(
                refs.stream().map(GenerationRefView::from).toList(),
                RequestIdFilter.currentRequestId(httpRequest));
    }

    /**
     * 生成申请材料（E.6-B1-a：local-template-v1 规则模板，非大模型）。
     *
     * <p>请求接收 kind、可选 matchId 与可选 hrMessage（仅 kind=reply 允许）。
     * hrMessage 视为<b>不可信输入</b>：只触发安全确认语，原文不会被回显或写入材料。
     * userId/事实/引用全部由服务端裁决。生成成功 = 草稿版本 + 引用快照，
     * <b>非人工批准、非已投递</b>。
     */
    @PostMapping("/{applicationId}/generate")
    public ApiResponse<GenerationOutcomeView> generate(
            @PathVariable("applicationId") long applicationId,
            @Valid @RequestBody GenerateMaterialRequest request,
            HttpServletRequest httpRequest) {
        long userId = currentUserProvider.requireCurrentUserId();
        ApplicationVersionKind kind = parseKind(request.kind());
        if (request.matchId() != null && request.matchId() <= 0) {
            throw new BusinessException(ApiErrorCode.INVALID_ARGUMENT, "matchId 必须为正整数");
        }
        MaterialGenerationService.GenerationOutcome outcome = generationService.generate(
                userId, applicationId,
                new MaterialGenerationService.GenerateCommand(
                        kind, request.matchId(), request.hrMessage(),
                        Boolean.TRUE.equals(request.jdTailored())));
        return ApiResponse.ok(
                GenerationOutcomeView.from(outcome),
                RequestIdFilter.currentRequestId(httpRequest));
    }

    /**
     * 为职位"创建或获取"申请（E.11 / E11-5：从职位详情进入定制材料流程的入口）。
     *
     * <p>幂等：同一用户同一职位只有一条申请（{@code uk_applications_user_job}），
     * 已存在时返回既有记录并置 {@code created=false}，HTTP 始终 200（不是 201）——
     * 因为"取用既有申请"与"新建申请"对调用方是同一件事：拿到 applicationId。
     *
     * <p>可选请求体 {@code {"resumeVersionId": <id>}}（E.11 修复）：新建时绑定该简历版本；
     * 已存在但尚未绑定时补写绑定；已绑定不覆盖（幂等，不因入口不同换版本）。
     * 不传 userId、不传 content：申请内容为空草稿，材料由既有生成流程产出。
     * 本端点<b>不</b>生成材料、<b>不</b>批准、<b>不</b>投递。
     */
    @PostMapping("/by-job/{jobId}")
    public ApiResponse<EnsureForJobView> ensureForJob(
            @PathVariable("jobId") long jobId,
            @RequestBody(required = false) EnsureForJobRequest request,
            HttpServletRequest httpRequest) {
        long userId = currentUserProvider.requireCurrentUserId();
        Long resumeVersionId = request == null ? null : request.resumeVersionId();
        validateOptionalIds(resumeVersionId, null);
        ApplicationService.EnsuredApplication ensured =
                applicationService.ensureForJob(userId, jobId, resumeVersionId);
        return ApiResponse.ok(new EnsureForJobView(ensured.application().id(), jobId,
                ensured.application().status().dbValue(), ensured.created(),
                ensured.application().resumeVersionId()),
                RequestIdFilter.currentRequestId(httpRequest));
    }

    private static void validateOptionalIds(Long resumeVersionId, Long jobMatchId) {
        if (resumeVersionId != null && resumeVersionId <= 0) {
            throw new BusinessException(ApiErrorCode.INVALID_ARGUMENT,
                    "resumeVersionId 必须为正整数");
        }
        if (jobMatchId != null && jobMatchId <= 0) {
            throw new BusinessException(ApiErrorCode.INVALID_ARGUMENT, "jobMatchId 必须为正整数");
        }
    }

    private static ApplicationVersionKind parseKind(String raw) {
        try {
            return ApplicationVersionKind.fromDbValue(raw);
        } catch (IllegalArgumentException ex) {
            throw new BusinessException(ApiErrorCode.INVALID_ARGUMENT, ex.getMessage());
        }
    }

    // ------------------------------------------------------------------
    // 请求 / 视图
    // ------------------------------------------------------------------

    /** 创建请求。 */
    public record CreateApplicationRequest(
            Long jobId, Long resumeVersionId, Long jobMatchId, String kind,
            String content, String notes) {
    }

    /** by-job 可选请求体：带 resumeVersionId 时绑定/补绑简历版本。 */
    public record EnsureForJobRequest(Long resumeVersionId) {
    }

    /** 编辑请求。 */
    public record EditContentRequest(String kind, String content) {
    }

    /**
     * 生成请求（kind 必填；matchId 可选；hrMessage 仅 reply 允许，视为不可信输入）。
     *
     * <p>{@code jdTailored}：仅 resume + matchId 时有效，按既有匹配报告重排事实并标注
     * JD 命中（不改写事实原文）。缺失时默认 false，行为与旧版完全一致。
     */
    public record GenerateMaterialRequest(
            String kind, Long matchId, String hrMessage, Boolean jdTailored) {
    }

    /** 生成结果视图（草稿语义明示：非人工批准、非已投递）。 */
    public record GenerationOutcomeView(
            Long applicationId,
            Long applicationVersionId,
            String kind,
            int versionNo,
            String generator,
            String content,
            String contentHash,
            List<String> sourceClaimIds,
            String applicationStatus,
            String modelStatus,
            String notice) {

        static GenerationOutcomeView from(
                com.jobpilot.application.service.MaterialGenerationService.GenerationOutcome outcome) {
            var version = outcome.version();
            List<String> sourceClaimIds = outcome.refs().stream()
                    .map(ref -> ref.claimId())
                    .distinct()
                    .toList();
            return new GenerationOutcomeView(
                    version.applicationId(), version.id(), version.kind().dbValue(),
                    version.versionNo(), outcome.generator(), version.content(),
                    version.contentHash(), sourceClaimIds,
                    "drafted", "NOT_CONFIGURED", outcome.notice());
        }
    }

    /** 引用记录请求。 */
    public record RecordGenerationRefsRequest(Long versionId, List<RefItem> refs) {
    }

    /** 单条引用。 */
    public record RefItem(int bulletIndex, String claimId, String evidenceId, String role) {
    }

    /** 摘要视图（列表）。 */
    public record ApplicationSummary(
            Long id, Long jobId, Long resumeVersionId, String status, String source,
            String createdAt, String updatedAt) {
    }

    /**
     * 申请视图（详情/创建）。
     *
     * <p>E.16 加性字段：{@code appliedAt / completionSource / completionNote /
     * failureReason} 取自 V15 既有列的真实当前值——投递记录与申请进度状态是
     * 两个维度；{@code completionSource=null} 表示"来源未记录"，前端不得推断为
     * 平台验证。既有字段与语义不变。
     */
    public record ApplicationView(
            Long id, Long jobId, Long resumeVersionId, String status, String source,
            String notes, String createdAt, String updatedAt,
            String appliedAt, String completionSource, String completionNote,
            String failureReason,
            List<VersionView> versions, Integer versionCount,
            boolean versionHistoryLostLikely,
            /** 当前存储模式：memory / jdbc（前端据此如实展示持久化边界）。 */
            String persistenceMode) {

        static ApplicationView from(
                com.jobpilot.application.domain.Application application,
                List<ApplicationVersion> versions, Integer versionCount, String persistenceMode) {
            return new ApplicationView(
                    application.id(), application.jobId(), application.resumeVersionId(),
                    application.status().dbValue(), application.source().dbValue(),
                    application.notes(), application.createdAt().toString(),
                    application.updatedAt().toString(),
                    application.appliedAt() == null ? null : application.appliedAt().toString(),
                    application.completionSource() == null
                            ? null : application.completionSource().dbValue(),
                    application.completionNote(),
                    application.failureReason(),
                    versions.stream().map(VersionView::from).toList(),
                    versionCount == null ? versions.size() : versionCount,
                    false,
                    persistenceMode);
        }

        static ApplicationView from(
                com.jobpilot.application.service.ApplicationService.ApplicationDetail detail,
                String persistenceMode) {
            ApplicationView base = from(detail.application(), detail.versions(),
                    detail.versions().size(), persistenceMode);
            // JDBC 模式下版本已落库，"重启丢失"启发式不适用（没有版本就是真的没有）。
            boolean lost = !com.jobpilot.config.PersistenceProperties.MODE_JDBC
                    .equals(persistenceMode) && detail.versionHistoryLostLikely();
            return base.withLostFlag(lost);
        }

        private ApplicationView withLostFlag(boolean lost) {
            return new ApplicationView(id(), jobId(), resumeVersionId(), status(), source(),
                    notes(), createdAt(), updatedAt(), appliedAt(), completionSource(),
                    completionNote(), failureReason(), versions(), versionCount(), lost,
                    persistenceMode());
        }
    }

    /**
     * 版本视图（E.10-C / N-6：补 {@code cause}）。
     *
     * <p>{@code cause} 取自 V16 既有列 {@code application_versions.cause}
     * （Q-17 已批准四值 create/user_edit/refine/regenerate），<b>不新增数据库字段</b>；
     * 与 {@code generator}（实现来源标识）语义独立。加性字段，既有消费者不受影响。
     */
    public record VersionView(
            Long id, Long applicationId, int versionNo, String kind, String cause,
            String content, String contentHash, String generator, String createdAt) {

        static VersionView from(ApplicationVersion version) {
            return new VersionView(version.id(), version.applicationId(), version.versionNo(),
                    version.kind().dbValue(), version.cause().dbValue(), version.content(),
                    version.contentHash(), version.generator(), version.createdAt().toString());
        }
    }

    /**
     * "为职位创建或获取申请"的响应（E.11 / E11-5）。
     *
     * @param applicationId 申请 id（后续材料生成/审查的唯一入口）
     * @param jobId         来源职位
     * @param status        申请状态（新建为 drafted）
     * @param created       true=本次新建；false=复用既有申请（幂等命中）
     */
    public record EnsureForJobView(
            Long applicationId, Long jobId, String status, boolean created,
            Long resumeVersionId) {
    }

    /** 引用视图。 */
    public record GenerationRefView(
            Long id, Long applicationVersionId, int bulletIndex, String claimId,
            String evidenceId, String role, String createdAt) {

        static GenerationRefView from(GenerationClaimRef ref) {
            return new GenerationRefView(ref.id(), ref.applicationVersionId(),
                    ref.bulletIndex(), ref.claimId(), ref.evidenceId(), ref.role().dbValue(),
                    ref.createdAt().toString());
        }
    }
}