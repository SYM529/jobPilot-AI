package com.jobpilot.resume.web;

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
import com.jobpilot.resume.domain.Resume;
import com.jobpilot.resume.domain.ResumeVersion;
import com.jobpilot.resume.service.ResumeOverviewService;
import com.jobpilot.resume.service.ResumeService;
import com.jobpilot.resume.service.ResumeVersionClaimService;
import com.jobpilot.user.service.CurrentUserProvider;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;

/**
 * 简历端点（E.3-A；E.12 扩展只读视图与证据关联）。
 *
 * <p><b>端点</b>：
 * <ul>
 *   <li>{@code POST /api/v1/resumes}（multipart：file + 可选 title）→ 201 详情；</li>
 *   <li>{@code GET /api/v1/resumes} → 当前用户的简历列表（含版本数/最近版本）；</li>
 *   <li>{@code GET /api/v1/resumes/{resumeId}} → 详情（含当前版本内容）；</li>
 *   <li>{@code GET /api/v1/resumes/{resumeId}/versions} → 版本列表（含是否当前版本与证据统计）；</li>
 *   <li>{@code GET /api/v1/resumes/{resumeId}/versions/{versionId}} → 版本详情；</li>
 *   <li>{@code GET /api/v1/resumes/{resumeId}/versions/{versionId}/claims} →
 *       该版本当前支撑的事实与证据（E.12 / E12-5，只读）；</li>
 *   <li>{@code PUT /api/v1/resumes/{resumeId}/versions/{versionId}/content} →
 *       追加 user_edit 版本并返回新版本（不覆盖历史）。</li>
 * </ul>
 *
 * <p><b>安全</b>：全部端点受认证守卫保护（{@code AuthenticationRequiredInterceptor} 清单登记）；
 * userId 只来自 {@link CurrentUserProvider}；任何越权/不存在统一 404（40403/40404），
 * 不泄露"存在但不属于你"。不提供任意文件下载端点（本期范围，见未实现边界报告）。
 *
 * <p><b>控制器职责边界</b>：只做"认证上下文 → 服务调用 → DTO 映射"，
 * 统计聚合在 {@link ResumeOverviewService}，证据准入在事实层
 * （{@link ResumeVersionClaimService} 只做归属校验 + 转调）。
 */
@RestController
@RequestMapping("/api/v1/resumes")
public class ResumeController {

    private final ResumeService resumeService;

    private final ResumeOverviewService overviewService;

    private final ResumeVersionClaimService versionClaimService;

    private final CurrentUserProvider currentUserProvider;

    public ResumeController(
            ResumeService resumeService,
            ResumeOverviewService overviewService,
            ResumeVersionClaimService versionClaimService,
            CurrentUserProvider currentUserProvider) {
        this.resumeService = resumeService;
        this.overviewService = overviewService;
        this.versionClaimService = versionClaimService;
        this.currentUserProvider = currentUserProvider;
    }

    /** 上传（PDF/DOCX/TXT）。201 返回详情；解析失败也是 201，但 parseStatus=failed 且 currentVersion=null。 */
    @PostMapping(consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    public ResponseEntity<ApiResponse<ResumeDtos.Detail>> upload(
            @RequestPart("file") MultipartFile file,
            @RequestParam(value = "title", required = false) String title,
            HttpServletRequest request) {
        long userId = currentUserProvider.requireCurrentUserId();
        byte[] content;
        try {
            content = file.getBytes();
        } catch (IOException ex) {
            // 读取上传流失败：这是请求体问题，不是服务端成功
            throw new BusinessException(ApiErrorCode.INVALID_ARGUMENT, "上传文件读取失败", ex);
        }
        ResumeService.UploadOutcome outcome =
                resumeService.upload(userId, file.getOriginalFilename(), title, content);
        return ResponseEntity.status(HttpStatus.CREATED)
                .body(ApiResponse.ok(
                        ResumeDtos.Detail.from(
                                overviewService.detail(userId, outcome.resume().id()),
                                outcome.version()),
                        RequestIdFilter.currentRequestId(request)));
    }

    /** 列表（创建时间倒序），附版本数与最近版本信息。 */
    @GetMapping
    public ApiResponse<List<ResumeDtos.Summary>> list(HttpServletRequest request) {
        long userId = currentUserProvider.requireCurrentUserId();
        List<ResumeDtos.Summary> items = overviewService.list(userId).stream()
                .map(ResumeDtos.Summary::from)
                .toList();
        return ApiResponse.ok(items, RequestIdFilter.currentRequestId(request));
    }

    /** 详情（含当前版本内容）。 */
    @GetMapping("/{resumeId}")
    public ApiResponse<ResumeDtos.Detail> detail(
            @PathVariable long resumeId, HttpServletRequest request) {
        long userId = currentUserProvider.requireCurrentUserId();
        ResumeOverviewService.ResumeOverview overview = overviewService.detail(userId, resumeId);
        Resume resume = overview.resume();
        ResumeVersion current = resumeService.currentVersion(resume).orElse(null);
        return ApiResponse.ok(
                ResumeDtos.Detail.from(overview, current),
                RequestIdFilter.currentRequestId(request));
    }

    /** 版本列表（version_no 升序），附"是否当前版本"与该版本的证据/事实数。 */
    @GetMapping("/{resumeId}/versions")
    public ApiResponse<List<ResumeDtos.VersionSummary>> versions(
            @PathVariable long resumeId, HttpServletRequest request) {
        long userId = currentUserProvider.requireCurrentUserId();
        Resume resume = resumeService.requireResume(userId, resumeId);
        List<ResumeOverviewService.VersionOverview> overviews =
                overviewService.versions(userId, resumeId);
        return ApiResponse.ok(
                ResumeDtos.VersionSummary.from(overviews, resume.fileType().extension()),
                RequestIdFilter.currentRequestId(request));
    }

    /** 版本详情（含文本）。 */
    @GetMapping("/{resumeId}/versions/{versionId}")
    public ApiResponse<ResumeDtos.VersionDetail> versionDetail(
            @PathVariable long resumeId, @PathVariable long versionId, HttpServletRequest request) {
        long userId = currentUserProvider.requireCurrentUserId();
        return ApiResponse.ok(
                ResumeDtos.VersionDetail.from(resumeService.requireVersion(userId, resumeId, versionId)),
                RequestIdFilter.currentRequestId(request));
    }

    /**
     * 该版本当前支撑的事实与证据（只读）。
     *
     * <p>空列表表示"这个版本还没有被任何事实引用"（尚未抽取或候选未被确认），
     * <b>不表示</b>"解析失败"或"事实无效"。
     */
    @GetMapping("/{resumeId}/versions/{versionId}/claims")
    public ApiResponse<List<ResumeDtos.VersionClaimView>> versionClaims(
            @PathVariable long resumeId, @PathVariable long versionId, HttpServletRequest request) {
        long userId = currentUserProvider.requireCurrentUserId();
        List<ResumeDtos.VersionClaimView> items =
                versionClaimService.claimsForVersion(userId, resumeId, versionId).stream()
                        .map(ResumeDtos.VersionClaimView::from)
                        .toList();
        return ApiResponse.ok(items, RequestIdFilter.currentRequestId(request));
    }

    /** 人工修改：追加新版本（source=user_edit），返回新版本详情。 */
    @PutMapping("/{resumeId}/versions/{versionId}/content")
    public ApiResponse<ResumeDtos.VersionDetail> editContent(
            @PathVariable long resumeId,
            @PathVariable long versionId,
            @Valid @RequestBody UpdateResumeContentRequest body,
            HttpServletRequest request) {
        long userId = currentUserProvider.requireCurrentUserId();
        ResumeVersion created =
                resumeService.createEditedVersion(userId, resumeId, versionId, body.content());
        return ApiResponse.ok(
                ResumeDtos.VersionDetail.from(created),
                RequestIdFilter.currentRequestId(request));
    }
}
