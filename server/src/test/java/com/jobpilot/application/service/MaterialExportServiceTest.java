package com.jobpilot.application.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.ByteArrayInputStream;

import org.apache.pdfbox.Loader;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.text.PDFTextStripper;
import org.apache.poi.xwpf.usermodel.XWPFDocument;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import com.jobpilot.common.exception.BusinessException;

/**
 * 材料导出（DOCX/PDF）测试。
 *
 * <p>验证：文件头正确、中文可提取（ATS 可读）、原文逐字不改写、非法格式拒绝。
 */
class MaterialExportServiceTest {

    private final MaterialExportService service = new MaterialExportService();

    private static final String SAMPLE = """
            目标职位：高级 Java 后端工程师（云启科技）

            【专业技能】
            - java
            - Spring Boot、MySQL、Redis、消息队列

            【工作与实习经历】
            - 云帆数据科技有限公司  2021.03 - 至今
            - 负责招聘平台核心服务的设计与开发，保障高并发场景下的稳定性。

            ——本材料由规则模板生成（local-template-v1，非大模型），请人工审核修改后使用。""";

    @Test
    @DisplayName("DOCX：文件头为 PK zip，中文内容可读回且逐字一致")
    void exportDocx() throws Exception {
        byte[] bytes = service.export("docx", SAMPLE);

        assertThat(bytes.length).isGreaterThan(1000);
        assertThat(bytes[0]).isEqualTo((byte) 'P');
        assertThat(bytes[1]).isEqualTo((byte) 'K');

        try (XWPFDocument doc = new XWPFDocument(new ByteArrayInputStream(bytes))) {
            String text = doc.getParagraphs().stream()
                    .map(p -> p.getText()).reduce("", (a, b) -> a + "\n" + b);
            assertThat(text).contains("目标职位：高级 Java 后端工程师（云启科技）");
            assertThat(text).contains("云帆数据科技有限公司  2021.03 - 至今");
            assertThat(text).contains("【专业技能】");
        }
    }

    @Test
    @DisplayName("PDF：文件头 %PDF，中文可提取（内嵌字体），原文逐字一致")
    void exportPdf() throws Exception {
        byte[] bytes = service.export("pdf", SAMPLE);

        assertThat(bytes.length).isGreaterThan(1000);
        assertThat(new String(bytes, 0, 5)).isEqualTo("%PDF-");

        try (PDDocument doc = Loader.loadPDF(bytes)) {
            String text = new PDFTextStripper().getText(doc);
            assertThat(text).contains("目标职位");
            assertThat(text).contains("高级 Java 后端工程师");
            assertThat(text).contains("云帆数据科技有限公司");
            assertThat(text).contains("Spring Boot、MySQL、Redis、消息队列");
        }
    }

    @Test
    @DisplayName("格式大小写不敏感；非法格式 → 400（INVALID_ARGUMENT）")
    void formatValidation() {
        assertThat(service.export("DOCX", "x")).isNotEmpty();

        assertThatThrownBy(() -> service.export("txt", "x"))
                .isInstanceOf(BusinessException.class)
                .satisfies(ex -> assertThat(((BusinessException) ex).errorCode().name())
                        .isEqualTo("INVALID_ARGUMENT"));
        assertThatThrownBy(() -> service.export(null, "x"))
                .isInstanceOf(BusinessException.class);
    }

    @Test
    @DisplayName("空内容也能导出（不抛异常，返回合法 PDF/DOCX）")
    void emptyContent() {
        byte[] pdf = service.export("pdf", "");
        assertThat(new String(pdf, 0, 5)).isEqualTo("%PDF-");
        byte[] docx = service.export("docx", "");
        assertThat(docx.length).isGreaterThan(100);
    }
}
