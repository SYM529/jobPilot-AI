package com.jobpilot.application.web;

import java.util.Locale;

import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import com.jobpilot.application.domain.ApplicationVersion;
import com.jobpilot.application.service.ApplicationService;
import com.jobpilot.application.service.MaterialExportService;
import com.jobpilot.user.service.CurrentUserProvider;

/**
 * 材料版本导出端点（P0-1 简历导出闭环）。
 *
 * <ul>
 *   <li>{@code GET /api/v1/applications/{applicationId}/versions/{versionId}/export?format=docx|pdf}
 *       → 以附件形式下载该版本的可读文件（ATS 友好）。</li>
 * </ul>
 *
 * <p><b>安全</b>：userId 只来自 {@link CurrentUserProvider}；版本归属校验走
 * {@link ApplicationService#version(long, long, long)}（跨用户 404）。
 * <b>内容</b>：导出的是已落库版本 content 原文，服务端只做排版包装，不改写。
 */
@RestController
public class MaterialExportController {

    private final ApplicationService applicationService;

    private final MaterialExportService exportService;

    private final CurrentUserProvider currentUserProvider;

    public MaterialExportController(
            ApplicationService applicationService,
            MaterialExportService exportService,
            CurrentUserProvider currentUserProvider) {
        this.applicationService = applicationService;
        this.exportService = exportService;
        this.currentUserProvider = currentUserProvider;
    }

    @GetMapping("/api/v1/applications/{applicationId}/versions/{versionId}/export")
    public ResponseEntity<byte[]> export(
            @PathVariable("applicationId") long applicationId,
            @PathVariable("versionId") long versionId,
            @RequestParam("format") String format) {
        long userId = currentUserProvider.requireCurrentUserId();
        ApplicationVersion version = applicationService.version(userId, applicationId, versionId);

        String normalized = format == null ? "" : format.trim().toLowerCase(Locale.ROOT);
        byte[] bytes = exportService.export(normalized, version.content());

        MediaType contentType = MaterialExportService.FORMAT_DOCX.equals(normalized)
                ? MediaType.parseMediaType(
                        "application/vnd.openxmlformats-officedocument.wordprocessingml.document")
                : MediaType.APPLICATION_PDF;
        String fileName = "jobpilot-" + version.kind().dbValue()
                + "-v" + version.versionNo() + "." + normalized;
        return ResponseEntity.ok()
                .header(HttpHeaders.CONTENT_DISPOSITION,
                        ContentDisposition.attachment().filename(fileName).build().toString())
                .contentType(contentType)
                .contentLength(bytes.length)
                .body(bytes);
    }
}
