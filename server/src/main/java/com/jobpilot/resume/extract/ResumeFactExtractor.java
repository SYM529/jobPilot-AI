package com.jobpilot.resume.extract;

import java.util.List;

/**
 * 简历事实抽取器（E.5-C）：从<b>已解析并验证</b>的简历纯文本产出候选事实。
 *
 * <p><b>模型边界（必须如实声明）</b>：
 * <ul>
 *   <li>当前唯一可用实现走内部 AI 服务（FastAPI）的<b>确定性规则抽取器</b>，
 *       不是大模型语义理解；</li>
 *   <li>真实模型能力为 {@code NOT_CONFIGURED}——未获外部模型服务商、
 *       API 密钥与数据出境授权之前，不会向任何外部服务发送简历正文；</li>
 *   <li>未配置内部密钥时返回 {@link #disabled()}：任务如实记为失败
 *       （{@code not_configured}），不伪装成功、不返回空候选冒充"抽取完成"。</li>
 * </ul>
 *
 * <p><b>不信任 AI 复述</b>：候选携带的证据文本与偏移会在 Spring 侧由
 * {@link FactCandidateValidator} 独立逐字校验——本接口返回什么，
 * 校验层就核什么，校验不过的候选永远进不了事实库。
 */
public interface ResumeFactExtractor {

    /**
     * 抽取候选事实。
     *
     * @param userId     已认证用户（进入 HMAC 签名范围，AI 服务据此识别可信身份）
     * @param resumeText 已解析的简历纯文本
     * @return 抽取结果；{@code failureReason != null} 表示本次抽取失败
     */
    ExtractionOutcome extract(long userId, String resumeText);

    /** 单条候选事实（数据未经校验，校验由 {@link FactCandidateValidator} 独立执行）。 */
    record FactCandidate(
            String category,
            String factText,
            String evidenceText,
            int startOffset,
            int endOffset,
            /**
             * 段落序号：<b>1-based</b>（E.9-R1，第一段为 1）；
             * {@code null} = 无法确定段落（E.9-R2），校验层据此跳过一致性判定。
             */
            Integer paragraph,
            Integer page,
            java.math.BigDecimal confidence) {
    }

    /**
     * 抽取结果。
     *
     * @param failureReason    失败原因（{@code null} = 成功）
     * @param extractorVersion 抽取器版本（成功时由 AI 服务返回）
     * @param modelStatus      真实模型接入状态（当前恒为 {@code NOT_CONFIGURED}）
     * @param realModel        是否大模型产出（当前恒为 {@code false}）
     * @param candidates       候选列表（失败时为空）
     */
    record ExtractionOutcome(
            String failureReason,
            String extractorVersion,
            String modelStatus,
            boolean realModel,
            List<FactCandidate> candidates) {

        public static ExtractionOutcome failure(String reason) {
            return new ExtractionOutcome(reason, null, "NOT_CONFIGURED", false, List.of());
        }
    }

    /** 未配置内部密钥时的降级实现：如实失败，绝不返回空候选冒充成功。 */
    static ResumeFactExtractor disabled() {
        return (userId, resumeText) -> ExtractionOutcome.failure("not_configured");
    }
}
