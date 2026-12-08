package com.jobpilot.job.service;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import com.jobpilot.common.api.ApiErrorCode;
import com.jobpilot.common.exception.BusinessException;
import com.jobpilot.resume.domain.ResumeFileType;
import com.jobpilot.resume.parse.ExtractionResult;
import com.jobpilot.resume.parse.ResumeTextExtractor;
import com.jobpilot.resume.service.ResumeUploadValidator;

/**
 * JD 文件文本提取（MVP #4：职位描述支持文本粘贴或文件上传）。
 *
 * <p><b>只提取、不落库</b>：本服务不上传/保存 JD 原件，也不创建职位；提取出的文本
 * 仅返回给前端填入编辑框，由用户核对后走既有 {@code POST /api/v1/jobs} 保存。
 * 这样职位数据仍由用户明确提交，符合"手动导入、不自动采集"的边界。
 *
 * <p><b>复用文档校验与解析</b>：扩展名/内容/大小校验复用
 * {@link ResumeUploadValidator}（PDF/DOCX/TXT，≤ 配置上限）；文本提取复用
 * {@link ResumeTextExtractor}（内部 AI 服务的文档解析，非外部模型）。
 *
 * <p><b>失败语义</b>：所有失败都转为明确的业务错误，不返回空文本冒充成功。
 */
public class JdExtractionService {

    private static final Logger log = LoggerFactory.getLogger(JdExtractionService.class);

    private final ResumeUploadValidator validator;

    private final ResumeTextExtractor extractor;

    public JdExtractionService(ResumeUploadValidator validator, ResumeTextExtractor extractor) {
        this.validator = validator;
        this.extractor = extractor;
    }

    /**
     * 校验并提取 JD 文件文本。
     *
     * @param userId           当前认证用户（内部调用签名覆盖该值）
     * @param originalFilename 客户端文件名（仅用于扩展名校验）
     * @param content          原始字节
     */
    public JdText extract(long userId, String originalFilename, byte[] content) {
        // validate 会完成空文件/大小/扩展名/内容一致性校验（失败抛 400/415）
        ResumeUploadValidator.ValidatedUpload validated =
                validator.validate(originalFilename, null, content);
        ResumeFileType type = validated.type();
        ExtractionResult result = extractor.extract(userId, content, type);
        if (!result.succeeded()) {
            log.warn("jd extraction failed type={} reason={}", type.extension(),
                    result.failureReason());
            throw mapFailure(result.failureReason());
        }
        return new JdText(result.text(), type.extension());
    }

    private static BusinessException mapFailure(String reason) {
        String normalized = reason == null ? "unknown" : reason;
        return switch (normalized) {
            case "ai_unavailable", "ai_invalid_response", "extractor_unauthenticated" ->
                    new BusinessException(ApiErrorCode.DEPENDENCY_UNAVAILABLE,
                            "文档解析服务暂时不可用，请稍后重试");
            case "extractor_disabled" ->
                    new BusinessException(ApiErrorCode.DEPENDENCY_UNAVAILABLE,
                            "文档解析未启用，无法从文件提取 JD");
            case "empty_text" ->
                    new BusinessException(ApiErrorCode.BUSINESS_ERROR,
                            "未从文件中提取到文本（可能是扫描件、空文件或无可提取文字）");
            case "encrypted_pdf" ->
                    new BusinessException(ApiErrorCode.BUSINESS_ERROR,
                            "PDF 已加密，无法提取文本");
            case "damaged_file", "invalid_document", "content_type_mismatch" ->
                    new BusinessException(ApiErrorCode.BUSINESS_ERROR,
                            "文件内容无法解析（可能已损坏或与扩展名不一致）");
            default -> new BusinessException(ApiErrorCode.BUSINESS_ERROR,
                    "文件解析失败（" + normalized + "）");
        };
    }

    /** 提取结果：文本 + 实际文件类型（pdf/docx/txt）。 */
    public record JdText(String text, String fileType) {
    }
}
