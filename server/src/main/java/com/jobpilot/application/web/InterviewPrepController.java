package com.jobpilot.application.web;

import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import com.jobpilot.application.service.InterviewPrepService;
import com.jobpilot.common.api.ApiResponse;
import com.jobpilot.common.web.RequestIdFilter;
import com.jobpilot.user.service.CurrentUserProvider;

import jakarta.servlet.http.HttpServletRequest;

/**
 * 面试准备端点（P1-4）。
 *
 * <p>{@code GET /api/v1/applications/{applicationId}/interview-prep}：
 * 基于已确认事实与既有匹配报告生成确定性面试问答草稿（只读，不落库、不改写事实）。
 * 跨用户/无申请统一 404；该职位尚无匹配报告时 404（需先发起匹配）。
 */
@RestController
@RequestMapping("/api/v1/applications")
public class InterviewPrepController {

    private final InterviewPrepService prepService;

    private final CurrentUserProvider currentUserProvider;

    public InterviewPrepController(
            InterviewPrepService prepService, CurrentUserProvider currentUserProvider) {
        this.prepService = prepService;
        this.currentUserProvider = currentUserProvider;
    }

    @GetMapping("/{applicationId}/interview-prep")
    public ApiResponse<InterviewPrepService.InterviewPrep> prep(
            @PathVariable("applicationId") long applicationId, HttpServletRequest httpRequest) {
        long userId = currentUserProvider.requireCurrentUserId();
        return ApiResponse.ok(prepService.prepare(userId, applicationId),
                RequestIdFilter.currentRequestId(httpRequest));
    }
}
