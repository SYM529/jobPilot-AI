package com.jobpilot.application.web;

import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import com.jobpilot.application.service.FollowUpService;
import com.jobpilot.common.api.ApiResponse;
import com.jobpilot.common.web.RequestIdFilter;
import com.jobpilot.user.service.CurrentUserProvider;

import jakarta.servlet.http.HttpServletRequest;

/**
 * 投递跟进提醒 + 结果复盘端点（P1-5）。只读派生，不修改任何申请状态。
 *
 * <p>{@code GET /api/v1/follow-ups}：返回当前用户全部申请的提醒与按状态复盘。
 */
@RestController
@RequestMapping("/api/v1")
public class FollowUpController {

    private final FollowUpService followUpService;

    private final CurrentUserProvider currentUserProvider;

    public FollowUpController(FollowUpService followUpService, CurrentUserProvider currentUserProvider) {
        this.followUpService = followUpService;
        this.currentUserProvider = currentUserProvider;
    }

    @GetMapping("/follow-ups")
    public ApiResponse<FollowUpService.Review> review(HttpServletRequest httpRequest) {
        long userId = currentUserProvider.requireCurrentUserId();
        return ApiResponse.ok(followUpService.review(userId),
                RequestIdFilter.currentRequestId(httpRequest));
    }
}
