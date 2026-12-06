package com.jobpilot.dashboard.web;

import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import com.jobpilot.common.api.ApiResponse;
import com.jobpilot.common.web.RequestIdFilter;
import com.jobpilot.dashboard.repository.DashboardRepository;
import com.jobpilot.dashboard.service.DashboardService;
import com.jobpilot.user.service.CurrentUserProvider;

import jakarta.servlet.http.HttpServletRequest;

/**
 * 工作台端点（E.11 / E11-1）。
 *
 * <p>只提供一个只读聚合：{@code GET /api/v1/dashboard/summary}。
 *
 * <p><b>安全</b>：userId 只来自 {@link CurrentUserProvider}（无请求参数/请求体通道），
 * 未认证一律 401；不存在的资源不会出现——这里只有"当前用户的计数"。
 *
 * <p><b>为什么不做成多个接口</b>：工作台首屏需要一次拿到全部数字；
 * 拆成 5 个接口会让首屏出现 5 个独立失败点，且前端要自己拼装"总数"，
 * 容易与后端口径漂移。列表类数据（最近职位/最近匹配）仍复用既有分页接口，
 * 各自独立加载、独立失败，互不拖垮。
 */
@RestController
@RequestMapping("/api/v1/dashboard")
public class DashboardController {

    private final DashboardService dashboardService;

    private final CurrentUserProvider currentUserProvider;

    public DashboardController(
            DashboardService dashboardService, CurrentUserProvider currentUserProvider) {
        this.dashboardService = dashboardService;
        this.currentUserProvider = currentUserProvider;
    }

    /** 当前用户的工作台计数。 */
    @GetMapping("/summary")
    public ApiResponse<SummaryView> summary(HttpServletRequest httpRequest) {
        long userId = currentUserProvider.requireCurrentUserId();
        DashboardService.Summary summary = dashboardService.summary(userId);
        DashboardRepository.Counts counts = summary.counts();
        return ApiResponse.ok(new SummaryView(
                counts.jobTotal(), counts.jobActive(), counts.jobClosed(),
                counts.jobMatched(), counts.jobHighMatch(), counts.matchTotal(),
                counts.applicationDraft(), summary.highMatchRule()),
                RequestIdFilter.currentRequestId(httpRequest));
    }

    /**
     * 工作台摘要视图。
     *
     * <p>字段名与前端 DTO 一一对应；{@code highMatchRule} 是<b>口径标识</b>而不是文案，
     * 由前端映射成中文说明（"最近一次匹配的整体判定为 matched"），
     * 这样口径变化时只需后端改标识、前端改一处文案。
     */
    public record SummaryView(
            long jobTotal,
            long jobActive,
            long jobClosed,
            long jobMatched,
            long jobHighMatch,
            long matchTotal,
            long applicationDraft,
            String highMatchRule) {
    }
}
