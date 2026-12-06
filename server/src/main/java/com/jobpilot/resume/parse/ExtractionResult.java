package com.jobpilot.resume.parse;

/**
 * 文本提取结果（E.3-A）。
 *
 * <p><b>不得伪装成功</b>：{@link #succeeded()} 为 true 时 {@link #text()} 必非空白；
 * 失败时 {@link #failureReason()} 必非空白且<b>只含</b>机器可读原因码
 * （如 {@code empty_text} / {@code damaged_file} / {@code pdf_parser_unavailable}），
 * 不含简历正文、不含异常堆栈。
 */
public record ExtractionResult(boolean succeeded, String text, String failureReason) {

    public static ExtractionResult success(String text) {
        if (text == null || text.isBlank()) {
            return failure("empty_text");
        }
        return new ExtractionResult(true, text, null);
    }

    public static ExtractionResult failure(String reason) {
        String normalized = (reason == null || reason.isBlank()) ? "unknown" : reason;
        return new ExtractionResult(false, null, normalized);
    }
}
