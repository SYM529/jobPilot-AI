package com.jobpilot.match.web;

import java.util.List;

import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import com.jobpilot.common.api.ApiResponse;
import com.jobpilot.common.web.RequestIdFilter;
import com.jobpilot.match.api.MatchViews;
import com.jobpilot.match.service.MatchNamingService;
import com.jobpilot.match.service.MatchService;
import com.jobpilot.user.service.CurrentUserProvider;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;

/**
 * 匹配端点（E.4-A）。
 *
 * <ul>
 *   <li>{@code POST /api/v1/matches} → 201 报告；</li>
 *   <li>{@code GET /api/v1/matches?page&amp;pageSize&amp;jobId} → 分页历史；</li>
 *   <li>{@code GET /api/v1/matches/{matchId}} → 报告详情。</li>
 * </ul>
 *
 * <p><b>安全</b>：三个端点全部登记在认证守卫清单中；userId 只来自
 * {@link CurrentUserProvider}；请求体没有 userId 通道；越权/不存在统一 404。
 * Controller 是薄委托层——打分、编解码、持久化都在 {@link MatchService}。
 */
@RestController
@RequestMapping("/api/v1/matches")
public class MatchController {

    private final MatchService matchService;

    private final MatchNamingService namingService;

    private final CurrentUserProvider currentUserProvider;

    public MatchController(MatchService matchService, MatchNamingService namingService,
            CurrentUserProvider currentUserProvider) {
        this.matchService = matchService;
        this.namingService = namingService;
        this.currentUserProvider = currentUserProvider;
    }

    /** 新建匹配（AI 未配置/不可用时返回 503，不返回伪成功）。 */
    @PostMapping
    public ResponseEntity<ApiResponse<MatchViews.Detail>> create(
            @Valid @RequestBody CreateMatchRequest request, HttpServletRequest httpRequest) {
        long userId = currentUserProvider.requireCurrentUserId();
        MatchViews.Detail detail = namingService.enrich(userId, matchService.create(userId,
                new MatchService.CreateCommand(
                        request.resumeId(), request.resumeVersionId(), request.jobId())));
        return ResponseEntity.status(HttpStatus.CREATED).body(
                ApiResponse.ok(detail, RequestIdFilter.currentRequestId(httpRequest)));
    }

    /** 分页历史（可按职位过滤）。 */
    @GetMapping
    public ApiResponse<MatchViews.Page> list(
            @RequestParam(defaultValue = "1") int page,
            @RequestParam(defaultValue = "20") int pageSize,
            @RequestParam(required = false) Long jobId,
            HttpServletRequest httpRequest) {
        long userId = currentUserProvider.requireCurrentUserId();
        MatchViews.Page result = namingService.enrich(
                userId, matchService.list(userId, jobId, page, pageSize));
        return ApiResponse.ok(result, RequestIdFilter.currentRequestId(httpRequest));
    }

    /** 报告详情（含逐条判定与证据）。 */
    @GetMapping("/{matchId}")
    public ApiResponse<MatchViews.Detail> detail(
            @PathVariable long matchId, HttpServletRequest httpRequest) {
        long userId = currentUserProvider.requireCurrentUserId();
        MatchViews.Detail detail = namingService.enrich(userId, matchService.detail(userId, matchId));
        return ApiResponse.ok(detail, RequestIdFilter.currentRequestId(httpRequest));
    }

    /** 供测试/文档：端点清单（不参与路由）。 */
    static List<String> endpoints() {
        return List.of("POST /api/v1/matches", "GET /api/v1/matches",
                "GET /api/v1/matches/{matchId}");
    }
}
