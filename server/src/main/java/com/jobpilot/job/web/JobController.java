package com.jobpilot.job.web;

import java.io.IOException;
import java.util.List;

import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RequestPart;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

import com.jobpilot.common.api.ApiErrorCode;
import com.jobpilot.common.api.ApiResponse;
import com.jobpilot.common.exception.BusinessException;
import com.jobpilot.common.web.RequestIdFilter;
import com.jobpilot.job.domain.JobLifecycleStatus;
import com.jobpilot.job.service.JdExtractionService;
import com.jobpilot.job.service.JdUrlImportService;
import com.jobpilot.job.service.JobService;
import com.jobpilot.user.service.CurrentUserProvider;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;

/**
 * 职位端点（E.3-B）。
 *
 * <ul>
 *   <li>{@code POST /api/v1/jobs} → 201 详情；</li>
 *   <li>{@code POST /api/v1/jobs/jd-extraction} → 从 PDF/DOCX/TXT 提取 JD 文本
 *       （不创建职位、不保存原件；用户核对后再 POST /jobs）；</li>
 *   <li>{@code GET /api/v1/jobs?page&amp;pageSize&amp;sort&amp;status} → 分页列表；</li>
 *   <li>{@code GET /api/v1/jobs/{jobId}} → 详情（含原始 JD 与字段来源）；</li>
 *   <li>{@code PUT /api/v1/jobs/{jobId}} → 整体更新；</li>
 *   <li>{@code PUT /api/v1/jobs/{jobId}/status} → 仅更新生命周期状态。</li>
 * </ul>
 *
 * <p><b>安全</b>：全部端点受认证守卫保护（拦截器清单登记）；userId 只来自
 * {@link CurrentUserProvider}；请求体无 userId 通道；越权/不存在统一 404 40405。
 */
@RestController
@RequestMapping("/api/v1/jobs")
public class JobController {

    private final JobService jobService;

    private final JdExtractionService jdExtractionService;

    private final JdUrlImportService jdUrlImportService;

    private final CurrentUserProvider currentUserProvider;

    public JobController(
            JobService jobService,
            JdExtractionService jdExtractionService,
            JdUrlImportService jdUrlImportService,
            CurrentUserProvider currentUserProvider) {
        this.jobService = jobService;
        this.jdExtractionService = jdExtractionService;
        this.jdUrlImportService = jdUrlImportService;
        this.currentUserProvider = currentUserProvider;
    }

    /** 新建职位。 */
    @PostMapping
    public ResponseEntity<ApiResponse<JobDtos.Detail>> create(
            @Valid @RequestBody CreateJobRequest request, HttpServletRequest httpRequest) {
        long userId = currentUserProvider.requireCurrentUserId();
        JobService.JobDetail detail = jobService.create(userId,
                new JobService.CreateJobCommand(
                        request.title(), request.company(), request.location(),
                        request.salaryText(), request.jdText(),
                        request.sourcePlatform(), request.sourceUrl()));
        return ResponseEntity.status(HttpStatus.CREATED).body(
                ApiResponse.ok(JobDtos.Detail.from(detail.job(), detail.provenance()),
                        RequestIdFilter.currentRequestId(httpRequest)));
    }

    /** 从文件提取 JD 文本（只提取，不创建职位）。 */
    @PostMapping(path = "/jd-extraction", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    public ApiResponse<JobDtos.JdExtraction> extractJd(
            @RequestPart("file") MultipartFile file, HttpServletRequest httpRequest) {
        long userId = currentUserProvider.requireCurrentUserId();
        byte[] content;
        try {
            content = file.getBytes();
        } catch (IOException ex) {
            throw new BusinessException(ApiErrorCode.INVALID_ARGUMENT, "上传文件读取失败", ex);
        }
        JobDtos.JdExtraction result = JobDtos.JdExtraction.from(
                jdExtractionService.extract(userId, file.getOriginalFilename(), content));
        return ApiResponse.ok(result, RequestIdFilter.currentRequestId(httpRequest));
    }

    /** 从网页链接导入 JD 文本（只提取，不创建职位；SSRF 防护见 JdUrlImportService）。 */
    @PostMapping("/jd-from-url")
    public ApiResponse<JobDtos.JdUrlImport> importJdFromUrl(
            @RequestBody JobDtos.JdUrlRequest request, HttpServletRequest httpRequest) {
        long userId = currentUserProvider.requireCurrentUserId();
        JobDtos.JdUrlImport result = JobDtos.JdUrlImport.from(
                jdUrlImportService.importFrom(request == null ? null : request.url()));
        return ApiResponse.ok(result, RequestIdFilter.currentRequestId(httpRequest));
    }

    /** 分页列表（默认 createdAt,desc；status 可选过滤；keyword 检索职位名/公司名）。 */
    @GetMapping
    public ApiResponse<JobDtos.Page> list(
            @RequestParam(defaultValue = "1") int page,
            @RequestParam(defaultValue = "20") int pageSize,
            @RequestParam(required = false) String sort,
            @RequestParam(required = false) String status,
            @RequestParam(required = false) String keyword,
            HttpServletRequest httpRequest) {
        long userId = currentUserProvider.requireCurrentUserId();
        JobService.JobPage result = jobService.list(userId, status, page, pageSize, sort, keyword);
        List<JobDtos.Summary> items = result.items().stream().map(JobDtos.Summary::from).toList();
        return ApiResponse.ok(
                new JobDtos.Page(items, result.page(), result.pageSize(),
                        result.total(), result.totalPages()),
                RequestIdFilter.currentRequestId(httpRequest));
    }

    /** 详情。 */
    @GetMapping("/{jobId}")
    public ApiResponse<JobDtos.Detail> detail(
            @PathVariable long jobId, HttpServletRequest httpRequest) {
        long userId = currentUserProvider.requireCurrentUserId();
        JobService.JobDetail detail = jobService.detail(userId, jobId);
        return ApiResponse.ok(JobDtos.Detail.from(detail.job(), detail.provenance()),
                RequestIdFilter.currentRequestId(httpRequest));
    }

    /** 整体更新。 */
    @PutMapping("/{jobId}")
    public ApiResponse<JobDtos.Detail> update(
            @PathVariable long jobId,
            @Valid @RequestBody UpdateJobRequest request,
            HttpServletRequest httpRequest) {
        long userId = currentUserProvider.requireCurrentUserId();
        JobLifecycleStatus status = request.lifecycleStatus() == null
                ? null
                : parseStatus(request.lifecycleStatus());
        JobService.JobDetail detail = jobService.update(userId, jobId,
                new JobService.UpdateJobCommand(
                        request.title(), request.company(), request.location(),
                        request.salaryText(), request.jdText(), request.sourcePlatform(),
                        request.sourceUrl(), status));
        return ApiResponse.ok(JobDtos.Detail.from(detail.job(), detail.provenance()),
                RequestIdFilter.currentRequestId(httpRequest));
    }

    /** 仅更新状态。 */
    @PutMapping("/{jobId}/status")
    public ApiResponse<JobDtos.Detail> updateStatus(
            @PathVariable long jobId,
            @Valid @RequestBody UpdateJobStatusRequest request,
            HttpServletRequest httpRequest) {
        long userId = currentUserProvider.requireCurrentUserId();
        JobService.JobDetail detail =
                jobService.updateStatus(userId, jobId, parseStatus(request.status()));
        return ApiResponse.ok(JobDtos.Detail.from(detail.job(), detail.provenance()),
                RequestIdFilter.currentRequestId(httpRequest));
    }

    private static JobLifecycleStatus parseStatus(String value) {
        try {
            return JobLifecycleStatus.fromDbValue(value.trim());
        } catch (IllegalArgumentException ex) {
            throw new BusinessException(ApiErrorCode.INVALID_ARGUMENT,
                    "status 取值必须是 active / closed / unknown");
        }
    }
}
