package com.jobpilot.application.verify;

import java.util.List;

import com.jobpilot.application.domain.ApplicationVersion;
import com.jobpilot.application.domain.GenerationClaimRef;
import com.jobpilot.claim.service.ClaimService;

/**
 * 结构替代型语义审查（LLM T6 未接入时的默认实现）。
 *
 * <p><b>为什么可以替代</b>：当前生成链路是服务端确定性组装——正文只由
 * {@link com.jobpilot.application.service.MaterialContentAssembler} 用已确认
 * Claim 的<b>原文</b>拼接，生成器没有任何自由文本通道（E.6-B1-a2）。因此
 * "夸大 / 改写 / 参与→主导"这类语义风险，在结构上已被
 * {@link MaterialVerifier} 的"Claim 原文必须逐字出现在正文"检查覆盖到很大程度。
 *
 * <p><b>如实声明</b>：本实现<b>不做</b>真正的语义推理。模式固定为
 * {@link VerificationReport.SemanticMode#STRUCTURAL_ONLY}，note 明确说明 LLM 未接入；
 * 存在无引用事实行时返回 {@link VerificationReport.SemanticReviewStatus#UNCERTAIN}，
 * 交人工裁决而不是猜测放行。
 */
public class StructuralSemanticReviewer implements SemanticReviewer {

    private static final String NOTE_CLEAN =
            "LLM 语义审查未配置（T6 未接入）：本次为结构替代模式。"
            + "当前生成器无自由文本通道，语义风险由「正文逐字包含 Claim 原文」的结构约束替代，"
            + "不表示已完成真实语义推理。";

    private static final String NOTE_UNCERTAIN =
            "存在无引用事实行；LLM 语义审查未配置（T6 未接入），"
            + "结构替代模式无法确认这些内容的语义，交人工裁决。";

    @Override
    public VerificationReport.SemanticReview review(
            long userId,
            ApplicationVersion version,
            List<GenerationClaimRef> refs,
            List<ClaimService.TraceItem> traceItems,
            boolean hasUnverifiedTokens) {
        if (hasUnverifiedTokens) {
            return new VerificationReport.SemanticReview(
                    VerificationReport.SemanticMode.STRUCTURAL_ONLY,
                    VerificationReport.SemanticReviewStatus.UNCERTAIN,
                    List.of(), NOTE_UNCERTAIN);
        }
        return new VerificationReport.SemanticReview(
                VerificationReport.SemanticMode.STRUCTURAL_ONLY,
                VerificationReport.SemanticReviewStatus.CLEAN,
                List.of(), NOTE_CLEAN);
    }
}
