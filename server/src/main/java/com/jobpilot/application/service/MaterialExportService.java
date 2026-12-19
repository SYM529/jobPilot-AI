package com.jobpilot.application.service;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.PDPageContentStream;
import org.apache.pdfbox.pdmodel.common.PDRectangle;
import org.apache.pdfbox.pdmodel.font.PDType0Font;
import org.apache.poi.xwpf.usermodel.XWPFDocument;
import org.apache.poi.xwpf.usermodel.XWPFParagraph;
import org.apache.poi.xwpf.usermodel.XWPFRun;

import com.jobpilot.common.api.ApiErrorCode;
import com.jobpilot.common.exception.BusinessException;

/**
 * 材料版本导出（ATS 友好：线性纯文本结构，无图片/无表格）。
 *
 * <p><b>只排版、不改写</b>：输入是服务端已落库的版本 content 原文，输出只是按行
 * 包一层 DOCX 段落 / PDF 文本行；不新增、不删除、不改写任何字符。
 *
 * <p>字体：PDF 内嵌 {@code /fonts/NotoSansCJKsc-Regular.otf}（Noto Sans CJK SC，
 * SIL OFL 1.1 许可）子集——容器内无中文字体，不内嵌会导致中文变成方框。
 */
public class MaterialExportService {

    public static final String FORMAT_DOCX = "docx";
    public static final String FORMAT_PDF = "pdf";

    private static final String FONT_RESOURCE = "/fonts/NotoSansSC-VF.ttf";

    /** A4 页边距与行参数（pt）。 */
    private static final float MARGIN = 50f;
    private static final float FONT_SIZE = 11f;
    private static final float LEADING = 16f;

    /**
     * 按格式导出为字节。
     *
     * @param format   {@code docx} 或 {@code pdf}（大小写不敏感）
     * @param content  材料版本正文（服务端落库原文）
     * @throws BusinessException 格式不支持或生成失败（400 / 500）
     */
    public byte[] export(String format, String content) {
        String normalized = format == null ? "" : format.trim().toLowerCase(Locale.ROOT);
        String text = content == null ? "" : content;
        return switch (normalized) {
            case FORMAT_DOCX -> exportDocx(text);
            case FORMAT_PDF -> exportPdf(text);
            default -> throw new BusinessException(ApiErrorCode.INVALID_ARGUMENT,
                    "导出格式仅支持 docx 或 pdf");
        };
    }

    /** DOCX：每行一个段落，小节标题（【…】整行）加粗。 */
    public byte[] exportDocx(String content) {
        try (XWPFDocument doc = new XWPFDocument();
             ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            for (String line : lines(content)) {
                XWPFParagraph paragraph = doc.createParagraph();
                XWPFRun run = paragraph.createRun();
                run.setText(line);
                if (isHeading(line)) {
                    run.setBold(true);
                }
            }
            doc.write(out);
            return out.toByteArray();
        } catch (IOException ex) {
            throw new BusinessException(ApiErrorCode.INTERNAL_ERROR, "生成 DOCX 失败");
        }
    }

    /** PDF：A4 纵向，按字符宽度自动换行，内嵌中文字体（子集）。 */
    public byte[] exportPdf(String content) {
        try (PDDocument doc = new PDDocument();
             ByteArrayOutputStream out = new ByteArrayOutputStream();
             InputStream fontStream = MaterialExportService.class.getResourceAsStream(FONT_RESOURCE)) {
            if (fontStream == null) {
                throw new BusinessException(ApiErrorCode.INTERNAL_ERROR,
                        "缺少内置中文字体资源（无法生成 PDF）");
            }
            PDType0Font font = PDType0Font.load(doc, fontStream, true);

            float pageWidth = PDRectangle.A4.getWidth();
            float pageHeight = PDRectangle.A4.getHeight();
            float maxWidth = pageWidth - 2 * MARGIN;

            PDPage page = new PDPage(PDRectangle.A4);
            doc.addPage(page);
            PDPageContentStream stream = new PDPageContentStream(doc, page);
            float y = pageHeight - MARGIN - FONT_SIZE;
            for (String rawLine : lines(content)) {
                boolean heading = isHeading(rawLine);
                float size = heading ? FONT_SIZE + 1f : FONT_SIZE;
                for (String line : wrap(font, rawLine, size, maxWidth)) {
                    if (y < MARGIN + size) {
                        stream.close();
                        page = new PDPage(PDRectangle.A4);
                        doc.addPage(page);
                        stream = new PDPageContentStream(doc, page);
                        y = pageHeight - MARGIN - size;
                    }
                    if (!line.isEmpty()) {
                        stream.beginText();
                        stream.setFont(font, size);
                        stream.newLineAtOffset(MARGIN, y);
                        stream.showText(line);
                        stream.endText();
                    }
                    y -= LEADING;
                }
            }
            stream.close();
            doc.save(out);
            return out.toByteArray();
        } catch (IOException ex) {
            throw new BusinessException(ApiErrorCode.INTERNAL_ERROR, "生成 PDF 失败");
        }
    }

    /** 按服务端落库的原文分行（保留空行，统一换行符）。 */
    private static List<String> lines(String content) {
        String text = content == null ? "" : content.replace("\r\n", "\n").replace('\r', '\n');
        return List.of(text.split("\n", -1));
    }

    /** 小节标题：整行以【开头并以】结尾。 */
    private static boolean isHeading(String line) {
        String t = line.trim();
        return t.startsWith("【") && t.endsWith("】");
    }

    /** 按字符宽度折行：优先在空格处断，超长无空格则在最大宽度处硬断。 */
    private static List<String> wrap(PDType0Font font, String line, float size, float maxWidth)
            throws IOException {
        List<String> result = new ArrayList<>();
        if (line.isEmpty()) {
            result.add("");
            return result;
        }
        StringBuilder current = new StringBuilder();
        float width = 0f;
        for (int i = 0; i < line.length(); i++) {
            char ch = line.charAt(i);
            String s = String.valueOf(ch);
            float charWidth = font.getStringWidth(s) * size / 1000f;
            if (width + charWidth > maxWidth && current.length() > 0) {
                int lastSpace = current.lastIndexOf(" ");
                if (lastSpace > 0) {
                    result.add(current.substring(0, lastSpace));
                    String rest = current.substring(lastSpace + 1);
                    current = new StringBuilder(rest);
                    width = 0f;
                    for (int k = 0; k < rest.length(); k++) {
                        width += font.getStringWidth(String.valueOf(rest.charAt(k))) * size / 1000f;
                    }
                } else {
                    result.add(current.toString());
                    current = new StringBuilder();
                    width = 0f;
                }
            }
            current.append(s);
            width += charWidth;
        }
        result.add(current.toString());
        return result;
    }
}
