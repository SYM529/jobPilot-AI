package com.jobpilot.match.domain;

import java.util.Objects;

/**
 * 匹配证据片段（E.4-A；E.5-A 支持用户陈述类证据；E.10-A 增加 Claim 版本与来源追溯）。
 *
 * <p>两类证据，偏移语义不同：
 * <ul>
 *   <li><b>{@link Origin#RESUME_EXCERPT}（简历摘录）</b>：{@code text} 与
 *       {@code startOffset}/{@code endOffset} 指向 {@code resume_versions.content}
 *       中的真实区间，调用方可自行核对——<b>偏移必填</b>；</li>
 *   <li><b>{@link Origin#CLAIM_EVIDENCE}（用户陈述）</b>：{@code text} 是用户确认的
 *       陈述原文，<b>不在简历正文里</b>——偏移为 {@code null}（不是 0，0 会指向
 *       简历开头并伪造锚点）；可追溯性由 {@code claimId/claimFamilyId/evidenceId} 提供。</li>
 * </ul>
 *
 * <p>不变量（E.5-A）：
 * <ul>
 *   <li>偏移要么成对为 {@code null}（用户陈述，追溯靠业务 ID），
 *       要么成对出现且 {@code endOffset - startOffset == text.length()}（逐字片段）；</li>
 *   <li>"陈述类不携带偏移"由证据源保证（{@code ClaimBackedEvidenceSource} 对
 *       {@code user_statement} 固定传 null），构造器不做 origin 级禁止——
 *       因为 {@code CLAIM_EVIDENCE + locator}（经 Claim 引用的简历摘录）是合法形态。</li>
 * </ul>
 *
 * <p><b>E.10-A 追溯字段</b>：{@code claimVersionNo} 与 {@code claimSourceType} 让报告能直接
 * 说明"这条证据来自哪一版事实、这版事实是简历解析出来的还是用户自己填的"。
 * 二者对 {@link Origin#RESUME_EXCERPT}（纯简历原文模式）为 {@code null}——
 * 那种模式没有 Claim，伪造版本号等于编造来源。
 *
 * @param origin             证据来源
 * @param text               证据原文（逐字 / 用户陈述原文）
 * @param startOffset        简历全文起始偏移（含）；陈述类为 null
 * @param endOffset          简历全文结束偏移（不含）；陈述类为 null
 * @param claimId            Claim 版本标识（简历摘录模式下为 null）
 * @param claimFamilyId      逻辑事实标识
 * @param evidenceId         证据标识
 * @param verificationStatus 事实验证状态
 * @param claimVersionNo     Claim 版本号（从 1 开始；无 Claim 时为 null）
 * @param claimSourceType    Claim 来源（{@code resume_parsed} / {@code user_provided} 等；无 Claim 时为 null）
 */
public record EvidenceExcerpt(
        Origin origin,
        String text,
        Integer startOffset,
        Integer endOffset,
        String claimId,
        String claimFamilyId,
        String evidenceId,
        String verificationStatus,
        Integer claimVersionNo,
        String claimSourceType) {

    /** 证据来源枚举。 */
    public enum Origin {
        /** 简历版本原文片段（逐字、带锚点）。 */
        RESUME_EXCERPT("resume_excerpt"),

        /** Claim 版本（保留取值，当前未作为独立来源使用）。 */
        CLAIM("claim"),

        /** 证据行（用户陈述等；锚点为 null，追溯靠业务 ID）。 */
        CLAIM_EVIDENCE("claim_evidence");

        private final String apiValue;

        Origin(String apiValue) {
            this.apiValue = apiValue;
        }

        public String apiValue() {
            return apiValue;
        }
    }

    public EvidenceExcerpt {
        Objects.requireNonNull(origin, "origin 不能为 null");
        Objects.requireNonNull(text, "证据原文不能为 null");
        if (text.isBlank()) {
            throw new IllegalArgumentException("证据原文不能为空白");
        }
        boolean anchored = startOffset != null || endOffset != null;
        if (origin == Origin.RESUME_EXCERPT && !anchored) {
            throw new IllegalArgumentException("简历摘录证据必须有原文偏移");
        }
        if (anchored) {
            if (startOffset == null || endOffset == null) {
                throw new IllegalArgumentException("证据偏移必须成对出现");
            }
            if (startOffset < 0 || endOffset < startOffset) {
                throw new IllegalArgumentException("证据偏移非法");
            }
            if (endOffset - startOffset != text.length()) {
                throw new IllegalArgumentException("证据偏移与文本长度不一致（证据必须是逐字片段）");
            }
            // 说明：origin=CLAIM_EVIDENCE + 偏移 = "经 Claim 引用的简历摘录"（有 locator），
            // 是合法形态；origin=CLAIM_EVIDENCE + 无偏移 = 用户陈述。
            // "陈述不得伪造简历锚点"由证据源（ClaimBackedEvidenceSource）保证：
            // 陈述类固定传 null，不在这里二次区分。
        }
        if (claimVersionNo != null && claimVersionNo < 1) {
            throw new IllegalArgumentException("claimVersionNo 若存在必须从 1 开始");
        }
    }

    /** 简历原文证据（逐字、带锚点；无 Claim 追溯信息）。 */
    public static EvidenceExcerpt ofResumeExcerpt(String text, int startOffset) {
        return new EvidenceExcerpt(
                Origin.RESUME_EXCERPT, text, startOffset, startOffset + text.length(),
                null, null, null, null, null, null);
    }

    /** 用户陈述证据（无简历锚点；可追溯性来自 claim / evidence 业务 ID）。 */
    public static EvidenceExcerpt ofClaimStatement(
            String text, String claimId, String claimFamilyId, String evidenceId,
            String verificationStatus, Integer claimVersionNo, String claimSourceType) {
        return new EvidenceExcerpt(
                Origin.CLAIM_EVIDENCE, text, null, null,
                claimId, claimFamilyId, evidenceId, verificationStatus,
                claimVersionNo, claimSourceType);
    }

    /** 是否携带简历原文锚点（前端据此决定是否显示"字符 A–B"）。 */
    public boolean hasResumeAnchor() {
        return startOffset != null;
    }
}
