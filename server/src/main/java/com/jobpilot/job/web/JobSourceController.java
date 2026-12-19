package com.jobpilot.job.web;

import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import com.jobpilot.common.api.ApiResponse;
import com.jobpilot.common.web.RequestIdFilter;
import com.jobpilot.job.service.RemoteOkJobSourceService;
import com.jobpilot.job.service.JobService;
import com.jobpilot.user.service.CurrentUserProvider;

import jakarta.servlet.http.HttpServletRequest;

/**
 * 公开职位源端点（P1-6，仅 RemoteOK；对外只读公开职位列表 + 导入为职位）。
 *
 * <ul>
 *   <li>{@code GET /api/v1/job-source/remoteok/search?keywords=java,spring&limit=20}
 *       → 候选列表（关键词粗排，非正式匹配分）；</li>
 *   <li>{@code POST /api/v1/job-source/remoteok/import} {@code {"candidateId":"remoteok:123"}}
 *       → 201 创建职位（复用 JobService 校验/去重/字段来源；重复 409 40904）。</li>
 * </ul>
 *
 * <p><b>安全</b>：两端点都受认证守卫保护（{@code /api/v1/job-source/**} 已登记拦截器清单）；
 * userId 只来自 {@link CurrentUserProvider}；服务端只访问硬编码的 remoteok.com，
 * 不接受用户 URL；不自动投递、不自动创建申请/匹配。
 */
@RestController
@RequestMapping("/api/v1/job-source")
public class JobSourceController {

    private final RemoteOkJobSourceService remoteOkJobSourceService;

    private final CurrentUserProvider currentUserProvider;

    public JobSourceController(
            RemoteOkJobSourceService remoteOkJobSourceService,
            CurrentUserProvider currentUserProvider) {
        this.remoteOkJobSourceService = remoteOkJobSourceService;
        this.currentUserProvider = currentUserProvider;
    }

    /** RemoteOK 关键词搜索（粗排候选）。 */
    @GetMapping("/remoteok/search")
    public ApiResponse<JobSourceDtos.SearchResult> searchRemoteOk(
            @RequestParam(required = false) String keywords,
            @RequestParam(defaultValue = "20") int limit,
            HttpServletRequest httpRequest) {
        currentUserProvider.requireCurrentUserId();
        RemoteOkJobSourceService.SearchResult result =
                remoteOkJobSourceService.search(keywords, limit);
        return ApiResponse.ok(JobSourceDtos.SearchResult.from(result),
                RequestIdFilter.currentRequestId(httpRequest));
    }

    /** 导入候选为职位（重复导入返回 409 40904；不会自动创建申请/匹配）。 */
    @PostMapping("/remoteok/import")
    public ResponseEntity<ApiResponse<JobDtos.Detail>> importRemoteOk(
            @RequestBody JobSourceDtos.ImportRequest request,
            HttpServletRequest httpRequest) {
        long userId = currentUserProvider.requireCurrentUserId();
        JobService.JobDetail detail = remoteOkJobSourceService.importCandidate(
                userId, request == null ? null : request.candidateId());
        return ResponseEntity.status(HttpStatus.CREATED).body(
                ApiResponse.ok(JobDtos.Detail.from(detail.job(), detail.provenance()),
                        RequestIdFilter.currentRequestId(httpRequest)));
    }
}
