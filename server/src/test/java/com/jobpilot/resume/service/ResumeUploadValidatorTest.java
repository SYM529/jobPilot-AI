package com.jobpilot.resume.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import com.jobpilot.common.api.ApiErrorCode;
import com.jobpilot.common.exception.BusinessException;
import com.jobpilot.resume.config.ResumeProperties;
import com.jobpilot.resume.domain.ResumeFileType;

/**
 * 上传校验测试（E.3-A §A1 / §六"文件上传测试"）。
 *
 * <p>覆盖：合法 PDF/DOCX、空文件、错误扩展名、扩展名与内容不一致、超限、
 * 路径穿越文件名（标题清洗）、损坏文件。
 */
class ResumeUploadValidatorTest {

    private ResumeProperties properties;

    private ResumeUploadValidator validator;

    @BeforeEach
    void setUp() {
        properties = new ResumeProperties();
        properties.setMaxFileSizeBytes(2048);
        validator = new ResumeUploadValidator(properties);
    }

    static byte[] docxBytes() {
        ByteArrayOutputStream buffer = new ByteArrayOutputStream();
        try (ZipOutputStream zip = new ZipOutputStream(buffer)) {
            zip.putNextEntry(new ZipEntry("[Content_Types].xml"));
            zip.write("<Types/>".getBytes(StandardCharsets.UTF_8));
            zip.closeEntry();
            zip.putNextEntry(new ZipEntry("word/document.xml"));
            zip.write("<w:document/>".getBytes(StandardCharsets.UTF_8));
            zip.closeEntry();
        } catch (Exception ex) {
            throw new IllegalStateException(ex);
        }
        return buffer.toByteArray();
    }

    static byte[] pdfBytes() {
        return "%PDF-1.7\n%\u00e2\u00e3\u00cf\u00d3\n".getBytes(StandardCharsets.ISO_8859_1);
    }

    @Test
    @DisplayName("合法 DOCX：通过，返回类型/标题/64 位 SHA-256")
    void validDocx() {
        ResumeUploadValidator.ValidatedUpload result =
                validator.validate("我的简历.docx", null, docxBytes());

        assertThat(result.type()).isEqualTo(ResumeFileType.DOCX);
        assertThat(result.title()).isEqualTo("我的简历");
        assertThat(result.sha256()).matches("[0-9a-f]{64}");
    }

    @Test
    @DisplayName("合法 PDF（仅校验层）：通过（解析不可用不在这里判定）")
    void validPdf() {
        ResumeUploadValidator.ValidatedUpload result =
                validator.validate("resume.pdf", "自定义标题", pdfBytes());

        assertThat(result.type()).isEqualTo(ResumeFileType.PDF);
        assertThat(result.title()).isEqualTo("自定义标题");
    }

    @Test
    @DisplayName("合法 TXT：UTF-8 通过；非 UTF-8 → 415")
    void validTxt() {
        ResumeUploadValidator.ValidatedUpload result = validator.validate(
                "resume.txt", "文本简历", "熟悉 Java\n".getBytes(StandardCharsets.UTF_8));
        assertThat(result.type()).isEqualTo(ResumeFileType.TXT);
        assertThat(result.title()).isEqualTo("文本简历");

        assertThatThrownBy(() -> validator.validate(
                "resume.txt", null, new byte[] {(byte) 0xFF, (byte) 0xFE, 'H', 0}))
                .isInstanceOf(BusinessException.class)
                .satisfies(ex -> assertThat(((BusinessException) ex).errorCode())
                        .isEqualTo(ApiErrorCode.UNSUPPORTED_MEDIA_TYPE));
    }

    @Test
    @DisplayName("空文件 → 400 40001")
    void emptyFile() {
        assertThatThrownBy(() -> validator.validate("a.pdf", null, new byte[0]))
                .isInstanceOf(BusinessException.class)
                .satisfies(ex -> assertThat(((BusinessException) ex).errorCode())
                        .isEqualTo(ApiErrorCode.INVALID_ARGUMENT));
    }

    @Test
    @DisplayName("超限文件 → 400 40001（上限来自配置）")
    void tooLarge() {
        byte[] oversized = new byte[2049];
        assertThatThrownBy(() -> validator.validate("a.pdf", null, oversized))
                .isInstanceOf(BusinessException.class)
                .hasMessageContaining("2 KB")
                .satisfies(ex -> assertThat(((BusinessException) ex).errorCode())
                        .isEqualTo(ApiErrorCode.INVALID_ARGUMENT));
    }

    @Test
    @DisplayName("错误扩展名（doc / rtf / zip / 无扩展名）→ 415 41501")
    void unsupportedExtension() {
        for (String name : new String[] {"a.doc", "a.rtf", "a.zip", "a"}) {
            assertThatThrownBy(() -> validator.validate(name, null, docxBytes()))
                    .as(name)
                    .isInstanceOf(BusinessException.class)
                    .satisfies(ex -> assertThat(((BusinessException) ex).errorCode())
                            .isEqualTo(ApiErrorCode.UNSUPPORTED_MEDIA_TYPE));
        }
    }

    @Test
    @DisplayName("扩展名与内容不一致 → 415 41501（只信内容，不信 Content-Type/扩展名）")
    void contentMismatch() {
        // .pdf 扩展名 + DOCX 内容
        assertThatThrownBy(() -> validator.validate("fake.pdf", null, docxBytes()))
                .isInstanceOf(BusinessException.class)
                .satisfies(ex -> assertThat(((BusinessException) ex).errorCode())
                        .isEqualTo(ApiErrorCode.UNSUPPORTED_MEDIA_TYPE));
        // .docx 扩展名 + PDF 内容
        assertThatThrownBy(() -> validator.validate("fake.docx", null, pdfBytes()))
                .isInstanceOf(BusinessException.class)
                .satisfies(ex -> assertThat(((BusinessException) ex).errorCode())
                        .isEqualTo(ApiErrorCode.UNSUPPORTED_MEDIA_TYPE));
    }

    @Test
    @DisplayName("损坏 DOCX（ZIP 结构破坏）→ 415，不进入存储")
    void damagedDocx() {
        byte[] damaged = new byte[] {'P', 'K', 3, 4, 1, 2, 3};
        assertThatThrownBy(() -> validator.validate("broken.docx", null, damaged))
                .isInstanceOf(BusinessException.class)
                .satisfies(ex -> assertThat(((BusinessException) ex).errorCode())
                        .isEqualTo(ApiErrorCode.UNSUPPORTED_MEDIA_TYPE));
    }

    @Test
    @DisplayName("U-5：默认上限恰为 10 MiB；10 MiB 通过、10 MiB + 1 字节拒绝，消息以 MB 表述")
    void defaultLimit_is10MiB() {
        ResumeProperties defaults = new ResumeProperties();
        assertThat(defaults.getMaxFileSizeBytes()).isEqualTo(10L * 1024 * 1024);
        ResumeUploadValidator defaultValidator = new ResumeUploadValidator(defaults);

        byte[] exactlyLimit = new byte[10 * 1024 * 1024];
        System.arraycopy("%PDF-".getBytes(), 0, exactlyLimit, 0, 5);
        ResumeUploadValidator.ValidatedUpload result =
                defaultValidator.validate("a.pdf", null, exactlyLimit);
        assertThat(result.type()).isEqualTo(ResumeFileType.PDF);

        byte[] oneByteOver = new byte[10 * 1024 * 1024 + 1];
        System.arraycopy("%PDF-".getBytes(), 0, oneByteOver, 0, 5);
        assertThatThrownBy(() -> defaultValidator.validate("b.pdf", null, oneByteOver))
                .isInstanceOf(BusinessException.class)
                .hasMessageContaining("10 MB")
                .hasMessageNotContaining("不得超过 0 MB")
                .satisfies(ex -> assertThat(((BusinessException) ex).errorCode())
                        .isEqualTo(ApiErrorCode.INVALID_ARGUMENT));
    }

    @Test
    @DisplayName("路径穿越文件名：标题只取最后一段，且不含目录分隔符（不参与磁盘路径）")
    void traversalFilename() {
        ResumeUploadValidator.ValidatedUpload result =
                validator.validate("../../etc/passwd.pdf", null, pdfBytes());
        assertThat(result.title()).isEqualTo("passwd");
        assertThat(result.title()).doesNotContain("/", "..", "\\");

        ResumeUploadValidator.ValidatedUpload windows =
                validator.validate("C:\\Users\\x\\..\\..\\secret.docx", null, docxBytes());
        assertThat(windows.title()).isEqualTo("secret");
        assertThat(windows.title()).doesNotContain("\\", "..", ":");
    }

    @Test
    @DisplayName("标题：用户输入优先；空白标题回退文件名；超长截断 200")
    void titleRules() {
        assertThat(validator.validate("a.pdf", "  自定义  ", pdfBytes()).title())
                .isEqualTo("自定义");
        assertThat(validator.validate("a.pdf", "   ", pdfBytes()).title())
                .isEqualTo("a");
        String longTitle = "标".repeat(300);
        assertThat(validator.validate("a.pdf", longTitle, pdfBytes()).title()).hasSize(200);
    }
}
