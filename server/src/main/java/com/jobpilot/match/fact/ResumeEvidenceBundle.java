package com.jobpilot.match.fact;

import java.util.ArrayList;
import java.util.List;

import com.jobpilot.match.domain.EvidenceExcerpt;

/**
 * 简历证据包（E.4-A）。
 *
 * <p>把"某一具体简历版本"的全文切分成**逐行证据**：每行是一个
 * {@link EvidenceExcerpt}，偏移指向全文中的真实区间。匹配结论引用这些片段，
 * 用户可据此回到简历原文核对。
 *
 * <p><b>为什么按行切</b>：行是简历里最自然的最小语义单元（一条经历、一项技能），
 * 而且偏移稳定、可复现。按段落切会让"一行里既有 Java 又有 Go"无法精确定位。
 *
 * @param resumeId        简历
 * @param resumeVersionId 版本
 * @param versionNo       版本号
 * @param fullText        版本全文
 * @param excerpts        逐行证据（已去除空白行，偏移与全文一致）
 * @param evidenceSource  证据来源标识（{@link #SOURCE_RESUME_TEXT} / {@link #SOURCE_CLAIMS}）——
 *                        必须由**证据源自己**声明，禁止由引擎猜：否则 claims 模式会把
 *                        "用户确认的事实"标成"简历原文抽取"（E.10-A 修复）
 */
public record ResumeEvidenceBundle(
        long resumeId,
        long resumeVersionId,
        int versionNo,
        String fullText,
        List<EvidenceExcerpt> excerpts,
        String evidenceSource) {

    /** 证据来源：简历版本原文（逐行切分，未经事实确认）。 */
    public static final String SOURCE_RESUME_TEXT = "resume_text";

    /** 证据来源：Claim / Evidence 事实层（仅已确认、非身份待定、同族最新版本）。 */
    public static final String SOURCE_CLAIMS = "claims";

    public ResumeEvidenceBundle {
        excerpts = excerpts == null ? List.of() : List.copyOf(excerpts);
        if (evidenceSource == null || evidenceSource.isBlank()) {
            throw new IllegalArgumentException("evidenceSource 不能为空（来源必须显式声明，不得由引擎猜）");
        }
    }

    /** 兼容构造：默认视为简历原文来源（E.4-A 行为）。 */
    public ResumeEvidenceBundle(
            long resumeId, long resumeVersionId, int versionNo,
            String fullText, List<EvidenceExcerpt> excerpts) {
        this(resumeId, resumeVersionId, versionNo, fullText, excerpts, SOURCE_RESUME_TEXT);
    }

    /** 由全文构造（逐行切分，跳过空白行）。 */
    public static ResumeEvidenceBundle of(
            long resumeId, long resumeVersionId, int versionNo, String fullText) {
        String text = fullText == null ? "" : fullText;
        List<EvidenceExcerpt> excerpts = new ArrayList<>();
        int index = 0;
        int length = text.length();
        while (index <= length) {
            int lineEnd = text.indexOf('\n', index);
            if (lineEnd < 0) {
                lineEnd = length;
            }
            String line = text.substring(index, lineEnd);
            String trimmed = line.strip();
            if (!trimmed.isEmpty() && trimmed.length() <= 2000) {
                int leading = line.length() - line.stripLeading().length();
                excerpts.add(EvidenceExcerpt.ofResumeExcerpt(trimmed, index + leading));
            }
            if (lineEnd == length) {
                break;
            }
            index = lineEnd + 1;
        }
        return new ResumeEvidenceBundle(resumeId, resumeVersionId, versionNo, text, excerpts);
    }

    /** 全文是否为空（无可用证据）。 */
    public boolean isEmpty() {
        return excerpts.isEmpty();
    }
}
