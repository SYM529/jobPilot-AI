package com.jobpilot.resume.domain;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * 文件类型判定测试（E.3-A §A1：扩展名 + 实际内容双向校验）。
 *
 * <p>重点：DOCX 不能只看 ZIP 魔数（任意 ZIP 都符合），必须含
 * {@code [Content_Types].xml} 与 {@code word/document.xml}。
 */
class ResumeFileTypeTest {

    private static byte[] docxLikeZip(boolean withContentTypes, boolean withDocument,
            boolean corrupt) {
        if (corrupt) {
            return new byte[] {'P', 'K', 3, 4, 9, 9, 9, 9};
        }
        ByteArrayOutputStream buffer = new ByteArrayOutputStream();
        try (ZipOutputStream zip = new ZipOutputStream(buffer)) {
            if (withContentTypes) {
                zip.putNextEntry(new ZipEntry("[Content_Types].xml"));
                zip.write("<Types/>".getBytes(StandardCharsets.UTF_8));
                zip.closeEntry();
            }
            if (withDocument) {
                zip.putNextEntry(new ZipEntry("word/document.xml"));
                zip.write("<w:document/>".getBytes(StandardCharsets.UTF_8));
                zip.closeEntry();
            }
        } catch (Exception ex) {
            throw new IllegalStateException(ex);
        }
        return buffer.toByteArray();
    }

    @Test
    @DisplayName("扩展名解析：pdf/docx/txt 大小写不敏感；doc/rtf/zip 等不支持")
    void fromExtension() {
        assertThat(ResumeFileType.fromExtension("简历.pdf")).contains(ResumeFileType.PDF);
        assertThat(ResumeFileType.fromExtension("RESUME.DOCX")).contains(ResumeFileType.DOCX);
        assertThat(ResumeFileType.fromExtension("resume.txt")).contains(ResumeFileType.TXT);
        assertThat(ResumeFileType.fromExtension("RESUME.TXT")).contains(ResumeFileType.TXT);
        assertThat(ResumeFileType.fromExtension("resume.doc")).isEmpty();
        assertThat(ResumeFileType.fromExtension("resume.rtf")).isEmpty();
        assertThat(ResumeFileType.fromExtension("resume.zip")).isEmpty();
        assertThat(ResumeFileType.fromExtension("resume")).isEmpty();
        assertThat(ResumeFileType.fromExtension(null)).isEmpty();
    }

    @Test
    @DisplayName("PDF：必须 %PDF- 开头；其他内容不匹配")
    void pdfContent() {
        assertThat(ResumeFileType.PDF.matchesContent("%PDF-1.7\n".getBytes(StandardCharsets.US_ASCII)))
                .isTrue();
        assertThat(ResumeFileType.PDF.matchesContent("not a pdf".getBytes(StandardCharsets.US_ASCII)))
                .isFalse();
        assertThat(ResumeFileType.PDF.matchesContent(new byte[0])).isFalse();
    }

    @Test
    @DisplayName("DOCX：ZIP 魔数 + 两个必需条目才匹配（普通 ZIP 不算 DOCX）")
    void docxContent() {
        assertThat(ResumeFileType.DOCX.matchesContent(
                docxLikeZip(true, true, false))).isTrue();
        // 只有 ZIP 魔数、缺条目：不是 DOCX
        assertThat(ResumeFileType.DOCX.matchesContent(
                docxLikeZip(false, true, false))).isFalse();
        assertThat(ResumeFileType.DOCX.matchesContent(
                docxLikeZip(true, false, false))).isFalse();
        // 损坏的 ZIP：不匹配（走"内容不符/损坏"路径）
        assertThat(ResumeFileType.DOCX.matchesContent(docxLikeZip(true, true, true))).isFalse();
        // PDF 内容冒充 DOCX：不匹配
        assertThat(ResumeFileType.DOCX.matchesContent("%PDF-1.7".getBytes(StandardCharsets.US_ASCII)))
                .isFalse();
    }

    @Test
    @DisplayName("TXT：严格 UTF-8（允许 BOM）、不含 NUL；非法编码不匹配")
    void txtContent() {
        assertThat(ResumeFileType.TXT.matchesContent(
                "熟悉 Java\n".getBytes(StandardCharsets.UTF_8))).isTrue();
        assertThat(ResumeFileType.TXT.matchesContent(
                new byte[] {(byte) 0xEF, (byte) 0xBB, (byte) 0xBF, 'H', 'i'})).isTrue();
        // 非 UTF-8（UTF-16 LE BOM）
        assertThat(ResumeFileType.TXT.matchesContent(
                new byte[] {(byte) 0xFF, (byte) 0xFE, 'H', 0})).isFalse();
        // 含 NUL
        assertThat(ResumeFileType.TXT.matchesContent(
                new byte[] {'a', 0, 'b'})).isFalse();
        assertThat(ResumeFileType.TXT.matchesContent(new byte[0])).isFalse();
    }

    @Test
    @DisplayName("扩展名 ↔ 内容交叉不匹配（pdf 内容配 docx 扩展名等）")
    void crossMismatch() {
        assertThat(ResumeFileType.PDF.matchesContent(docxLikeZip(true, true, false))).isFalse();
        assertThat(ResumeFileType.DOCX.matchesContent("%PDF-1.7".getBytes(StandardCharsets.US_ASCII)))
                .isFalse();
    }
}
