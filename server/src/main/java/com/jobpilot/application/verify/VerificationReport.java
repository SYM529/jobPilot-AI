package com.jobpilot.application.verify;

import java.time.Instant;
import java.util.List;

/**
 * 材料核验报告（phase-d-claims-verifier §3.1–§3.3）。
 *
 * <p><b>只读产物</b>：报告按需计算，不持久化；结果绑定
 * {@code application_version_id + content_hash}，版本内容一旦变化即需重新核验。
 *
 * <p><b>分层</b>：{@link ProgramCheck} 是确定性程序检查（非 LLM）；
 * {@link SemanticReview} 是独立语义审查（当前 T6 未接入时为结构替代模式）。
 * 三态由两者共同决定，<b>禁止</b>仅凭语义"通过"判定 PASSED。
 */
public record VerificationReport(
        VerificationStatus status,
        long applicationId,
        long versionId,
        int versionNo,
        String kind,
        String contentHash,
        ProgramCheck programCheck,
        SemanticReview semanticReview,
        Instant verifiedAt) {

    public VerificationReport {
        if (status == null) {
            throw new IllegalArgumentException("status 不能为 null");
        }
        if (programCheck == null) {
            throw new IllegalArgumentException("programCheck 不能为 null");
        }
        if (semanticReview == null) {
            throw new IllegalArgumentException("semanticReview 不能为 null");
        }
        if (verifiedAt == null) {
            throw new IllegalArgumentException("verifiedAt 不能为 null");
        }
    }

    /**
     * 程序化检查结果（确定性代码）。
     *
     * @param errors           阻断性错误（存在即 FAILED）
     * @param warnings         非阻断提示（存在即 NEEDS_REVIEW）
     * @param unverifiedTokens 无引用事实行（存在即 NEEDS_REVIEW）
     */
    public record ProgramCheck(
            List<String> errors, List<String> warnings, List<String> unverifiedTokens) {

        public ProgramCheck {
            errors = errors == null ? List.of() : List.copyOf(errors);
            warnings = warnings == null ? List.of() : List.copyOf(warnings);
            unverifiedTokens = unverifiedTokens == null
                    ? List.of() : List.copyOf(unverifiedTokens);
        }
    }

    /**
     * 语义审查结果。
     *
     * @param mode   审查模式；{@link SemanticMode#STRUCTURAL_ONLY} 表示 LLM 未配置
     * @param status 审查结论；{@link SemanticReviewStatus#MUST_FIX} 时整份报告 FAILED
     * @param issues 结构化问题（location / problem / severity / fix）
     * @param note   模式与结论的说明（必须如实声明 LLM 未接入，不得伪装已语义审查）
     */
    public record SemanticReview(
            SemanticMode mode, SemanticReviewStatus status, List<Issue> issues, String note) {

        public SemanticReview {
            if (mode == null || status == null) {
                throw new IllegalArgumentException("mode / status 不能为 null");
            }
            issues = issues == null ? List.of() : List.copyOf(issues);
        }
    }

    /** 结构化问题条目。 */
    public record Issue(String location, String problem, String severity, String fix) {
    }

    /** 语义审查模式。 */
    public enum SemanticMode {

        /** 仅结构约束（LLM T6 未配置）：以"引用正文逐字包含 Claim 原文"替代语义判断。 */
        STRUCTURAL_ONLY,

        /** 真实 LLM 语义审查。 */
        LLM
    }

    /** 语义审查结论。 */
    public enum SemanticReviewStatus {

        /** 未发现问题。 */
        CLEAN,

        /** 存在轻微问题，交人工审核。 */
        MINOR_ISSUES,

        /** 存在必须修复的问题，整份报告 FAILED。 */
        MUST_FIX,

        /** 无法判断，不猜测、不放行，交人工审核。 */
        UNCERTAIN
    }
}
