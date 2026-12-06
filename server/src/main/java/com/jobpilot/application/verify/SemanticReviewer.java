package com.jobpilot.application.verify;

import java.util.List;

import com.jobpilot.application.domain.ApplicationVersion;
import com.jobpilot.application.domain.GenerationClaimRef;
import com.jobpilot.claim.service.ClaimService;

/**
 * 语义审查端口（phase-d-claims-verifier §3.2 / §3.4）。
 *
 * <p>真实实现应调用独立 LLM T6（与生成 Agent 不同实例/模型）。当前阶段 T6
 * 未接入，装配 {@link StructuralSemanticReviewer}：如实标注
 * {@link VerificationReport.SemanticMode#STRUCTURAL_ONLY}，不伪装已做语义审查。
 *
 * <p><b>边界</b>：实现只能返回审查结论，<b>不得</b>修改 Claim、版本或审批状态；
 * LLM 的"通过"不能单独作为 PASSED 依据（程序检查必须同时通过）。
 */
public interface SemanticReviewer {

    /**
     * 审查一个材料版本。
     *
     * @param userId              认证上下文中的可信用户标识（LLM 实现用于内部 HMAC 签名；
     *                            结构实现不使用）
     * @param version             被核验的不可变版本（含 content 与 contentHash）
     * @param refs                该版本的引用快照（原样，不解析 Claim 最新内容）
     * @param traceItems          引用对应的当前事实与证据（只读）
     * @param hasUnverifiedTokens 程序检查是否发现无引用事实行
     */
    VerificationReport.SemanticReview review(
            long userId,
            ApplicationVersion version,
            List<GenerationClaimRef> refs,
            List<ClaimService.TraceItem> traceItems,
            boolean hasUnverifiedTokens);
}
