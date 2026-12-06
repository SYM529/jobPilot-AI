package com.jobpilot.application.verify;

import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * 材料核验配置（阶段 D 第 7 项 Verifier）。
 *
 * <p>前缀 {@code app.verification}。{@code semantic-reviewer} 决定装配哪个
 * {@link SemanticReviewer}：
 * <ul>
 *   <li>{@code structural}（<b>默认</b>）：结构替代模式，不调用外部模型；</li>
 *   <li>{@code llm}：调用内部 FastAPI T6 语义审查端点
 *       （{@code POST /api/v1/verification/semantic}，HMAC 签名）。
 *       未配置 {@code app.ai.base-url} / {@code app.ai.internal-secret} 时启动失败；
 *       T6 模型本身 NOT_CONFIGURED 时核验结果为 {@code UNCERTAIN}（需人工审核），
 *       不会自动放行。</li>
 * </ul>
 *
 * <p>非法值在绑定阶段抛异常（启动失败），避免静默回退导致“以为在做语义审查”。
 */
@ConfigurationProperties(prefix = "app.verification")
public class VerificationProperties {

    /** 结构替代语义审查（默认，不调用外部模型）。 */
    public static final String REVIEWER_STRUCTURAL = "structural";

    /** 内部 T6 LLM 语义审查。 */
    public static final String REVIEWER_LLM = "llm";

    private String semanticReviewer = REVIEWER_STRUCTURAL;

    public String getSemanticReviewer() {
        return semanticReviewer;
    }

    public void setSemanticReviewer(String semanticReviewer) {
        String value = semanticReviewer == null ? REVIEWER_STRUCTURAL : semanticReviewer.strip();
        if (!REVIEWER_STRUCTURAL.equals(value) && !REVIEWER_LLM.equals(value)) {
            throw new IllegalArgumentException(
                    "app.verification.semantic-reviewer 只允许 structural 或 llm，收到："
                            + semanticReviewer);
        }
        this.semanticReviewer = value;
    }
}
