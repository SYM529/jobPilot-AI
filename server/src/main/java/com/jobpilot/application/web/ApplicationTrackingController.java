package com.jobpilot.application.web;

import java.time.Instant;
import java.util.List;

import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

import com.jobpilot.application.domain.Application;
import com.jobpilot.application.service.ApplicationTrackingService;
import com.jobpilot.common.api.ApiResponse;
import com.jobpilot.common.web.RequestIdFilter;
import com.jobpilot.user.service.CurrentUserProvider;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

/**
 * 求职申请跟踪端点（E.16）。
 *
 * <p><b>边界</b>：
 * <ul>
 *   <li>userId 只来自 {@link CurrentUserProvider}，不接受客户端传入；</li>
 *   <li>{@code completion_source} 由服务端固定写 {@code user_reported}，
 *       请求体<b>不接受来源参数</b>；用户自述永不显示为平台验证；</li>
 *   <li>不自动投递、不自动登录招聘平台、不自动发送任何消息；</li>
 *   <li>报告 = 用户自述记录，<b>不触发任何状态机、不改变材料/审批语义</b>；</li>
 *   <li>跨用户统一 404（不泄露存在性）；沿用既有错误码（40001/40409/42201），不新增。</li>
 * </ul>
 */
@RestController
public class ApplicationTrackingController {

    private final ApplicationTrackingService service;

    private final CurrentUserProvider currentUserProvider;

    public ApplicationTrackingController(
            ApplicationTrackingService service, CurrentUserProvider currentUserProvider) {
        this.service = service;
        this.currentUserProvider = currentUserProvider;
    }

    /**
     * 申请活动时间线（只读）：申请创建 / 材料版本 / 审批审计事件 / 用户报告（自述）。
     * 每条事件都有真实时间与来源；{@code derived=true} 表示事件由申请当前记录派生
     * （进展审计为内存承载、重启丢失时的补充，不伪造历史）。
     */
    @GetMapping("/api/v1/applications/{applicationId}/timeline")
    public ApiResponse<List<ApplicationTrackingService.TimelineEvent>> timeline(
            @PathVariable("applicationId") long applicationId, HttpServletRequest httpRequest) {
        long userId = currentUserProvider.requireCurrentUserId();
        return ApiResponse.ok(
                service.timeline(userId, applicationId),
                RequestIdFilter.currentRequestId(httpRequest));
    }

    /**
     * 用户手动报告申请进展（全部为 user_reported 自述）。
     *
     * <p>{@code event=delivered}：记录投递（不改申请状态、来源固定 user_reported）；
     * {@code event=completed/failed/withdrawn}：回填终态（仅三值，终态后不可再变更）。
     * <b>报告已投递 ≠ 平台验证投递</b>；报告完成 ≠ 平台验证结果。
     */
    @PostMapping("/api/v1/applications/{applicationId}/report")
    public ApiResponse<ReportResultView> report(
            @PathVariable("applicationId") long applicationId,
            @Valid @RequestBody ReportRequest request, HttpServletRequest httpRequest) {
        long userId = currentUserProvider.requireCurrentUserId();
        ApplicationTrackingService.ReportResult result = service.report(userId, applicationId,
                new ApplicationTrackingService.ReportCommand(
                        request.event(), request.appliedAt(), request.note()));
        return ApiResponse.ok(ReportResultView.from(result),
                RequestIdFilter.currentRequestId(httpRequest));
    }

    // ------------------------------------------------------------------
    // 请求 / 视图
    // ------------------------------------------------------------------

    /**
     * 报告请求。
     *
     * <p><b>故意没有 source / status 自由字段</b>：来源由服务端固定
     * {@code user_reported}；状态仅由 event 语义决定（终态三值白名单），客户端
     * 传入任何"平台验证"类信息都会被忽略/拒绝（未知字段全局严格反序列化 → 400）。
     */
    public record ReportRequest(
            @NotBlank(message = "缺少 event") String event,
            Instant appliedAt,
            @Size(max = 2000, message = "备注不得超过 2000 字符") String note) {
    }

    /** 报告结果（before/after 快照 + 如实提示）。 */
    public record ReportResultView(
            String event,
            ApplicationStateView before,
            ApplicationStateView after,
            String notice) {

        static ReportResultView from(ApplicationTrackingService.ReportResult result) {
            return new ReportResultView(
                    result.event(),
                    ApplicationStateView.from(result.before()),
                    ApplicationStateView.from(result.after()),
                    "已记录为用户自述（user_reported），未经平台验证；"
                            + "报告投递不等于平台确认，报告完成不等于平台验证结果。");
        }
    }

    /** 申请状态快照（仅跟踪相关列；before/after 对比用）。 */
    public record ApplicationStateView(
            long id,
            String status,
            String appliedAt,
            String completionSource,
            String completionNote,
            String failureReason,
            String updatedAt) {

        static ApplicationStateView from(Application application) {
            return new ApplicationStateView(
                    application.id(),
                    application.status().dbValue(),
                    application.appliedAt() == null ? null : application.appliedAt().toString(),
                    application.completionSource() == null
                            ? null : application.completionSource().dbValue(),
                    application.completionNote(),
                    application.failureReason(),
                    application.updatedAt().toString());
        }
    }
}
