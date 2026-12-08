package com.jobpilot.job.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import java.nio.charset.StandardCharsets;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import com.jobpilot.common.api.ApiErrorCode;
import com.jobpilot.common.exception.BusinessException;
import com.jobpilot.resume.config.ResumeProperties;
import com.jobpilot.resume.domain.ResumeFileType;
import com.jobpilot.resume.parse.ExtractionResult;
import com.jobpilot.resume.parse.ResumeTextExtractor;
import com.jobpilot.resume.service.ResumeUploadValidator;

/** JD 文件提取服务测试：校验复用、提取成功与失败映射。 */
class JdExtractionServiceTest {

    private ResumeTextExtractor extractor;

    private JdExtractionService service;

    @BeforeEach
    void setUp() {
        ResumeProperties properties = new ResumeProperties();
        properties.setMaxFileSizeBytes(2048);
        extractor = mock(ResumeTextExtractor.class);
        service = new JdExtractionService(new ResumeUploadValidator(properties), extractor);
    }

    @Test
    @DisplayName("合法 TXT：返回提取文本与文件类型")
    void extractsTextFromValidTxt() {
        byte[] content = "岗位职责：负责后端服务".getBytes(StandardCharsets.UTF_8);
        when(extractor.extract(7L, content, ResumeFileType.TXT))
                .thenReturn(ExtractionResult.success("岗位职责：负责后端服务"));

        JdExtractionService.JdText result = service.extract(7L, "jd.txt", content);

        assertThat(result.text()).isEqualTo("岗位职责：负责后端服务");
        assertThat(result.fileType()).isEqualTo("txt");
    }

    @Test
    @DisplayName("不支持的扩展名：415，且不调用解析器")
    void rejectsUnsupportedExtension() {
        byte[] content = "not a jd".getBytes(StandardCharsets.UTF_8);

        assertThatThrownBy(() -> service.extract(7L, "jd.rtf", content))
                .isInstanceOf(BusinessException.class)
                .satisfies(ex -> assertThat(((BusinessException) ex).errorCode())
                        .isEqualTo(ApiErrorCode.UNSUPPORTED_MEDIA_TYPE));
        verifyNoInteractions(extractor);
    }

    @Test
    @DisplayName("内容与扩展名不一致：415")
    void rejectsContentMismatch() {
        byte[] content = "plain text pretending to be pdf".getBytes(StandardCharsets.UTF_8);

        assertThatThrownBy(() -> service.extract(7L, "jd.pdf", content))
                .isInstanceOf(BusinessException.class)
                .satisfies(ex -> assertThat(((BusinessException) ex).errorCode())
                        .isEqualTo(ApiErrorCode.UNSUPPORTED_MEDIA_TYPE));
        verifyNoInteractions(extractor);
    }

    @Test
    @DisplayName("空文本：422，且给出可理解原因")
    void mapsEmptyTextToBusinessError() {
        byte[] content = "   ".getBytes(StandardCharsets.UTF_8);
        when(extractor.extract(7L, content, ResumeFileType.TXT))
                .thenReturn(ExtractionResult.failure("empty_text"));

        assertThatThrownBy(() -> service.extract(7L, "jd.txt", content))
                .isInstanceOf(BusinessException.class)
                .satisfies(ex -> {
                    BusinessException business = (BusinessException) ex;
                    assertThat(business.errorCode()).isEqualTo(ApiErrorCode.BUSINESS_ERROR);
                    assertThat(business.getMessage()).contains("未从文件中提取到文本");
                });
    }

    @Test
    @DisplayName("AI 解析不可用：503，不伪装成功")
    void mapsAiUnavailableToDependencyUnavailable() {
        byte[] content = "岗位职责".getBytes(StandardCharsets.UTF_8);
        when(extractor.extract(7L, content, ResumeFileType.TXT))
                .thenReturn(ExtractionResult.failure("ai_unavailable"));

        assertThatThrownBy(() -> service.extract(7L, "jd.txt", content))
                .isInstanceOf(BusinessException.class)
                .satisfies(ex -> assertThat(((BusinessException) ex).errorCode())
                        .isEqualTo(ApiErrorCode.DEPENDENCY_UNAVAILABLE));
    }
}
