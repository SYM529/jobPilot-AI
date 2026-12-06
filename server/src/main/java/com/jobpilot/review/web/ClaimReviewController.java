package com.jobpilot.review.web;

import java.util.List;

import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import com.jobpilot.common.api.ApiErrorCode;
import com.jobpilot.common.api.ApiResponse;
import com.jobpilot.common.exception.BusinessException;
import com.jobpilot.common.web.RequestIdFilter;
import com.jobpilot.review.domain.ClaimReviewStatus;
import com.jobpilot.review.service.ClaimReviewService;
import com.jobpilot.user.service.CurrentUserProvider;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Positive;

/**
 * 人工复核端点（E.20-F）。
 *
 * <p><b>边界</b>：全部端点只读写"复核任务与复核记录"，不改材料正文、不改
 * {@code content_hash}、不改审批状态、不改申请状态、不生成材料、不投递。
 *
 * <p><b>身份</b>：{@code userId} 只来自 {@link CurrentUserProvider}，请求体里没有该字段；
 * 跨用户一律 404（{@code 40412} 复核任务 / {@code 40409} 申请 / {@code 40407} 事实）。
 */
@RestController
public class ClaimReviewController {

    private final ClaimReviewService service;

    private final CurrentUserProvider currentUserProvider;

    public ClaimReviewController(
            ClaimReviewService service, CurrentUserProvider currentUserProvider) {
        this.service = service;
        this.currentUserProvider = currentUserProvider;
    }

    /** 发起人工复核（绑定具体材料版本，不绑定"申请当前版本"）。 */
    @PostMapping("/api/v1/claim-reviews")
    public ApiResponse<TaskView> create(
            @Valid @RequestBody CreateReviewRequest request, HttpServletRequest httpRequest) {
        long userId = currentUserProvider.requireCurrentUserId();
        return ApiResponse.ok(
                TaskView.from(service.create(userId, new ClaimReviewService.CreateCommand(
                        request.claimFamilyId(), request.claimId(),
                        request.applicationId(), request.applicationVersionId()))),
                RequestIdFilter.currentRequestId(httpRequest));
    }

    /** 复核任务列表；{@code status} 省略表示全部。 */
    @GetMapping("/api/v1/claim-reviews")
    public ApiResponse<PageView> list(
            @RequestParam(name = "status", required = false) String status,
            @RequestParam(name = "page", defaultValue = "1") int page,
            @RequestParam(name = "pageSize", defaultValue = "20") int pageSize,
            HttpServletRequest httpRequest) {
        long userId = currentUserProvider.requireCurrentUserId();
        ClaimReviewService.Page result = service.list(userId, parseStatus(status), page, pageSize);
        return ApiResponse.ok(
                new PageView(result.items().stream().map(TaskView::from).toList(),
                        result.total(), result.page(), result.pageSize()),
                RequestIdFilter.currentRequestId(httpRequest));
    }

    /** 复核任务详情 + 全部历史记录。 */
    @GetMapping("/api/v1/claim-reviews/{taskId}")
    public ApiResponse<DetailView> detail(
            @PathVariable("taskId") long taskId, HttpServletRequest httpRequest) {
        long userId = currentUserProvider.requireCurrentUserId();
        return ApiResponse.ok(
                DetailView.from(service.detail(userId, taskId)),
                RequestIdFilter.currentRequestId(httpRequest));
    }

    /** 只取历史记录（详情里已包含，便于前端单独刷新）。 */
    @GetMapping("/api/v1/claim-reviews/{taskId}/records")
    public ApiResponse<List<RecordView>> records(
            @PathVariable("taskId") long taskId, HttpServletRequest httpRequest) {
        long userId = currentUserProvider.requireCurrentUserId();
        return ApiResponse.ok(
                service.detail(userId, taskId).records().stream().map(RecordView::from).toList(),
                RequestIdFilter.currentRequestId(httpRequest));
    }

    /**
     * 提交复核结论。
     *
     * <p>{@code status} 只接受 {@code reviewed} 或 {@code needs_update}；
     * 重复提交追加历史、不覆盖旧记录。
     */
    @PostMapping("/api/v1/claim-reviews/{taskId}/records")
    public ApiResponse<DetailView> submit(
            @PathVariable("taskId") long taskId,
            @Valid @RequestBody SubmitReviewRequest request, HttpServletRequest httpRequest) {
        long userId = currentUserProvider.requireCurrentUserId();
        return ApiResponse.ok(
                DetailView.from(service.submit(userId, taskId,
                        parseSubmitStatus(request.status()), request.note())),
                RequestIdFilter.currentRequestId(httpRequest));
    }

    private static ClaimReviewStatus parseStatus(String raw) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        try {
            return ClaimReviewStatus.fromDbValue(raw.trim());
        } catch (IllegalArgumentException ex) {
            throw new BusinessException(ApiErrorCode.INVALID_ARGUMENT,
                    "status 只能是 pending / reviewed / needs_update");
        }
    }

    private static ClaimReviewStatus parseSubmitStatus(String raw) {
        if (raw == null || raw.isBlank()) {
            throw new BusinessException(ApiErrorCode.INVALID_ARGUMENT, "status 不能为空");
        }
        try {
            return ClaimReviewStatus.fromDbValue(raw.trim());
        } catch (IllegalArgumentException ex) {
            throw new BusinessException(ApiErrorCode.INVALID_ARGUMENT,
                    "status 只能是 reviewed / needs_update");
        }
    }

    /** 创建请求：四个 id 全部必填，且都会被服务端回查（不信任客户端）。 */
    public record CreateReviewRequest(
            @NotBlank String claimFamilyId,
            @NotBlank String claimId,
            @Positive long applicationId,
            @Positive long applicationVersionId) {
    }

    /** 提交请求：说明可选（允许为空），长度上限由服务端校验。 */
    public record SubmitReviewRequest(String status, String note) {
    }

    /** 复核任务视图（同时暴露四个 id，前端据此展示事实版本与材料版本）。 */
    public record TaskView(
            long taskId, String status, String claimFamilyId, String claimId, int claimVersionNo,
            long applicationId, long applicationVersionId, int materialVersionNo,
            String note, Long reviewedBy, String reviewedAt, int revision,
            String createdAt, String updatedAt) {

        static TaskView from(com.jobpilot.review.domain.ClaimReviewTask task) {
            return new TaskView(task.id(), task.status().dbValue(), task.claimFamilyId(),
                    task.claimId(), task.claimVersionNo(), task.applicationId(),
                    task.applicationVersionId(), task.materialVersionNo(), task.note(),
                    task.reviewedBy(),
                    task.reviewedAt() == null ? null : task.reviewedAt().toString(),
                    task.revision(), task.createdAt().toString(), task.updatedAt().toString());
        }
    }

    /**
     * 历史记录视图。
     *
     * <p>E.20-G：{@code revision} 为该记录对应的任务版本号（服务端真实值，
     * 客户端不可指定）；同一任务的历史 revision 严格递增且唯一。
     */
    public record RecordView(
            long recordId, int revision, String status, String note, long reviewedBy,
            String createdAt) {

        static RecordView from(com.jobpilot.review.domain.ClaimReviewRecord record) {
            return new RecordView(record.id(), record.revision(), record.status().dbValue(),
                    record.note(), record.reviewedBy(), record.createdAt().toString());
        }
    }

    /** 详情视图 = 任务 + 历史 + 族最新版本（服务端 currentOfFamily 实时口径）。 */
    public record DetailView(TaskView task, List<RecordView> records,
            Integer familyLatestVersionNo) {

        static DetailView from(ClaimReviewService.TaskDetail detail) {
            return new DetailView(TaskView.from(detail.task()),
                    detail.records().stream().map(RecordView::from).toList(),
                    detail.familyLatestVersionNo());
        }
    }

    /** 分页视图。 */
    public record PageView(List<TaskView> items, long total, int page, int pageSize) {
    }
}
