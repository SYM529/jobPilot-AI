package com.jobpilot.aitask.web;

import java.util.List;

import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import com.jobpilot.aitask.service.AiTaskService;
import com.jobpilot.common.api.ApiResponse;
import com.jobpilot.common.web.RequestIdFilter;
import com.jobpilot.user.service.CurrentUserProvider;

import jakarta.servlet.http.HttpServletRequest;

/**
 * 异步任务端点（MVP #13）。
 *
 * <ul>
 *   <li>{@code POST /api/v1/resumes/{resumeId}/versions/{versionId}/fact-extraction/async}
 *       → 入队（202），与既有同步端点并存，不改变同步行为；</li>
 *   <li>{@code GET /api/v1/ai-tasks/{taskId}} → 查询单任务；</li>
 *   <li>{@code GET /api/v1/ai-tasks?limit=20} → 当前用户最近任务。</li>
 * </ul>
 *
 * <p>userId 只来自认证上下文；跨用户统一 40413。
 */
@RestController
public class AiTaskController {

    private final AiTaskService service;

    private final CurrentUserProvider currentUserProvider;

    public AiTaskController(AiTaskService service, CurrentUserProvider currentUserProvider) {
        this.service = service;
        this.currentUserProvider = currentUserProvider;
    }

    @PostMapping("/api/v1/resumes/{resumeId}/versions/{versionId}/fact-extraction/async")
    public ResponseEntity<ApiResponse<AiTaskService.TaskView>> enqueueFactExtraction(
            @PathVariable("resumeId") long resumeId,
            @PathVariable("versionId") long versionId,
            @RequestHeader(name = "Idempotency-Key", required = false) String idempotencyKey,
            HttpServletRequest httpRequest) {
        long userId = currentUserProvider.requireCurrentUserId();
        AiTaskService.TaskView task = service.enqueueFactExtraction(
                userId, resumeId, versionId, idempotencyKey);
        return ResponseEntity.status(HttpStatus.ACCEPTED)
                .body(ApiResponse.ok(task, RequestIdFilter.currentRequestId(httpRequest)));
    }

    @GetMapping("/api/v1/ai-tasks/{taskId}")
    public ApiResponse<AiTaskService.TaskView> task(
            @PathVariable("taskId") long taskId, HttpServletRequest httpRequest) {
        long userId = currentUserProvider.requireCurrentUserId();
        return ApiResponse.ok(
                service.get(userId, taskId), RequestIdFilter.currentRequestId(httpRequest));
    }

    @GetMapping("/api/v1/ai-tasks")
    public ApiResponse<List<AiTaskService.TaskView>> tasks(
            @RequestParam(name = "limit", defaultValue = "20") int limit,
            HttpServletRequest httpRequest) {
        long userId = currentUserProvider.requireCurrentUserId();
        return ApiResponse.ok(
                service.list(userId, limit), RequestIdFilter.currentRequestId(httpRequest));
    }
}
