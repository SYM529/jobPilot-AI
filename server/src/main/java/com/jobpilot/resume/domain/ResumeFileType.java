package com.jobpilot.resume.domain;

import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.Locale;

/**
 * 简历文件类型（E.3-A，第一期仅 PDF / DOCX）。
 *
 * <p><b>校验策略</b>：扩展名与实际内容<b>双向校验</b>——
 * <ul>
 *   <li>扩展名只用于"用户意图"判断，<b>绝不</b>单独作为信任依据；</li>
 *   <li>内容校验靠文件魔数：PDF 以 {@code %PDF-} 开头；DOCX 是 ZIP（{@code PK\x03\x04}）
 *       且必须包含 {@code [Content_Types].xml} 与 {@code word/document.xml}——
 *       仅看 ZIP 魔数无法区分 DOCX 与任意 ZIP。</li>
 * </ul>
 * 不支持的格式（DOC / 图片 / ZIP / RTF 等）在上传入口拒绝，不进入存储。
 */
public enum ResumeFileType {

    /** PDF：魔数 {@code %PDF-}（规范允许前 1KB 内偏移，本节按第 0 字节严格校验）。 */
    PDF("pdf", "application/pdf"),

    /** DOCX（OOXML）：ZIP 容器 + 两个必需条目。 */
    DOCX("docx",
            "application/vnd.openxmlformats-officedocument.wordprocessingml.document");

    private final String extension;

    private final String contentType;

    ResumeFileType(String extension, String contentType) {
        this.extension = extension;
        this.contentType = contentType;
    }

    public String extension() {
        return extension;
    }

    public String contentType() {
        return contentType;
    }

    /** 由扩展名解析（大小写不敏感）；不支持的类型返回 {@link java.util.Optional#empty()}。 */
    public static java.util.Optional<ResumeFileType> fromExtension(String filename) {
        if (filename == null) {
            return java.util.Optional.empty();
        }
        String lower = filename.toLowerCase(Locale.ROOT);
        for (ResumeFileType type : values()) {
            if (lower.endsWith("." + type.extension)) {
                return java.util.Optional.of(type);
            }
        }
        return java.util.Optional.empty();
    }

    /** 内容是否符合本类型的结构特征（不是完整解析，只做"类型一致性"校验）。 */
    public boolean matchesContent(byte[] content) {
        if (content == null || content.length == 0) {
            return false;
        }
        return switch (this) {
            case PDF -> startsWith(content, "%PDF-".getBytes(StandardCharsets.US_ASCII));
            case DOCX -> isDocxContainer(content);
        };
    }

    private static boolean startsWith(byte[] content, byte[] prefix) {
        return content.length >= prefix.length
                && Arrays.equals(Arrays.copyOf(content, prefix.length), prefix);
    }

    /**
     * DOCX 判定：ZIP 魔数 + 必需条目。
     *
     * <p>用 {@link java.util.zip.ZipInputStream} 读取条目名（不解压内容）；
     * 读取失败（损坏 ZIP）一律视为不匹配——损坏文件走"解析失败"路径，不伪装成合法上传。
     */
    private static boolean isDocxContainer(byte[] content) {
        if (content.length < 4
                || content[0] != 'P' || content[1] != 'K'
                || content[2] != 3 || content[3] != 4) {
            return false;
        }
        boolean hasContentTypes = false;
        boolean hasDocument = false;
        try (java.util.zip.ZipInputStream zip =
                     new java.util.zip.ZipInputStream(new java.io.ByteArrayInputStream(content))) {
            java.util.zip.ZipEntry entry;
            int guard = 0;
            while ((entry = zip.getNextEntry()) != null && guard++ < 4096) {
                String name = entry.getName();
                if ("[Content_Types].xml".equals(name)) {
                    hasContentTypes = true;
                } else if ("word/document.xml".equals(name)) {
                    hasDocument = true;
                }
                if (hasContentTypes && hasDocument) {
                    return true;
                }
            }
        } catch (java.io.IOException ex) {
            return false;
        }
        return false;
    }
}
