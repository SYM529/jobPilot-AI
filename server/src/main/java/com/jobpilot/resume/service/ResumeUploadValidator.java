package com.jobpilot.resume.service;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;

import com.jobpilot.common.api.ApiErrorCode;
import com.jobpilot.common.exception.BusinessException;
import com.jobpilot.resume.config.ResumeProperties;
import com.jobpilot.resume.domain.Resume;
import com.jobpilot.resume.domain.ResumeFileType;

/**
 * 上传校验（E.3-A §A1）：扩展名 + 实际内容 + 大小 + 空文件 + 标题清洗 + SHA-256。
 *
 * <p><b>不信任 Content-Type</b>：浏览器给的 MIME 可以任意伪造，这里只信
 * "扩展名 ↔ 魔数/结构"的一致性（{@link ResumeFileType#matchesContent}）。
 *
 * <p><b>失败语义</b>：
 * <ul>
 *   <li>无文件 / 空文件 / 超限 → 400 {@code 40001}（带消息，不含文件名正文）；</li>
 *   <li>扩展名不支持 / 内容与扩展名不符 → 415 {@code 41501}。</li>
 * </ul>
 * 校验<b>全部在存储与数据库写入之前</b>完成——非法文件不会留下任何痕迹。
 */
public class ResumeUploadValidator {

    private final ResumeProperties properties;

    public ResumeUploadValidator(ResumeProperties properties) {
        this.properties = properties;
    }

    /**
     * 校验并返回上传元信息。
     *
     * @param originalFilename 客户端文件名（只取扩展名与标题基底，永不用于磁盘路径）
     * @param requestedTitle   用户可选标题（为空时从文件名生成）
     * @param content          原始字节
     */
    public ValidatedUpload validate(String originalFilename, String requestedTitle, byte[] content) {
        if (content == null || content.length == 0) {
            throw new BusinessException(ApiErrorCode.INVALID_ARGUMENT, "文件不能为空");
        }
        if (content.length > properties.getMaxFileSizeBytes()) {
            throw new BusinessException(ApiErrorCode.INVALID_ARGUMENT,
                    "文件不得超过 " + humanSize(properties.getMaxFileSizeBytes()));
        }
        ResumeFileType type = ResumeFileType.fromExtension(originalFilename)
                .orElseThrow(() -> new BusinessException(ApiErrorCode.UNSUPPORTED_MEDIA_TYPE,
                        "仅支持 PDF、DOCX 或 TXT 格式"));
        if (!type.matchesContent(content)) {
            // 扩展名与实际内容不一致（或文件损坏）：统一 415，不泄露具体检测细节
            throw new BusinessException(ApiErrorCode.UNSUPPORTED_MEDIA_TYPE,
                    "文件内容与扩展名不一致或文件已损坏");
        }
        String title = sanitizeTitle(requestedTitle, originalFilename);
        return new ValidatedUpload(type, title, sha256Hex(content));
    }

    /**
     * 标题清洗：优先用户输入；否则取文件名主名。
     *
     * <p>只保留展示语义：去掉目录部分（{@code /}、{@code \}）、控制字符与首尾空白，
     * 截断到 200。清洗后的标题<b>不参与</b>磁盘路径。
     */
    static String sanitizeTitle(String requestedTitle, String originalFilename) {
        String candidate = requestedTitle;
        if (candidate == null || candidate.isBlank()) {
            candidate = stripExtension(lastPathSegment(originalFilename));
        }
        String cleaned = candidate == null ? "" : candidate
                .replaceAll("[\\p{Cntrl}]", "")
                .trim();
        if (cleaned.isEmpty()) {
            cleaned = "未命名简历";
        }
        return cleaned.length() > Resume.TITLE_MAX_LENGTH
                ? cleaned.substring(0, Resume.TITLE_MAX_LENGTH)
                : cleaned;
    }

    /** 取最后一个路径段（同时处理 {@code /} 与 {@code \}；{@code ..} 之类不参与路径拼接）。 */
    static String lastPathSegment(String filename) {
        if (filename == null) {
            return "";
        }
        String normalized = filename.replace('\\', '/');
        int slash = normalized.lastIndexOf('/');
        return slash >= 0 ? normalized.substring(slash + 1) : normalized;
    }

    private static String stripExtension(String filename) {
        int dot = filename.lastIndexOf('.');
        return dot > 0 ? filename.substring(0, dot) : filename;
    }

    private static String humanSize(long bytes) {
        if (bytes >= 1024L * 1024L) {
            return (bytes / (1024L * 1024L)) + " MB";
        }
        if (bytes >= 1024L) {
            return (bytes / 1024L) + " KB";
        }
        return bytes + " 字节";
    }

    static String sha256Hex(byte[] content) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            return HexFormat.of().formatHex(digest.digest(content));
        } catch (NoSuchAlgorithmException ex) {
            throw new IllegalStateException("JVM 缺少 SHA-256", ex);
        }
    }

    /** 校验结果（类型 / 标题 / 内容摘要）。 */
    public record ValidatedUpload(ResumeFileType type, String title, String sha256) {
    }
}
