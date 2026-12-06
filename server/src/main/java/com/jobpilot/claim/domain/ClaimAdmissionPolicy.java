package com.jobpilot.claim.domain;

import java.util.Objects;

/**
 * 事实准入策略（唯一判定点）。
 *
 * <p><b>为什么必须集中在一处</b>：design 要求"只注入已验证、未删除、
 * family 非身份待定"的 Claim（architecture L327 / claims-verifier L109）。
 * 如果每个调用方各自写 {@code if (verified)}，迟早会漏掉某一条；
 * 因此把判定收敛为纯函数，匹配、生成、导出全部调用它。
 *
 * <p>判定次序固定（先看身份、再看状态），原因：身份待定的 Claim
 * <b>连"是否已验证"都不该被讨论</b>——它必须整族排除，
 * 不得通过"但它 verified 了"来绕过。
 */
public final class ClaimAdmissionPolicy {

    private ClaimAdmissionPolicy() {
    }

    /**
     * 准入判定。
     *
     * @param claim    事实（可为 null，表示不存在）
     * @param identity 所属 family 的身份状态（不得为 null；未知即视为待定，见实现说明）
     * @return 判定结果（含拒绝原因码，便于前端与日志说明"为什么没被使用"）
     */
    public static Admission evaluate(Claim claim, ClaimIdentityStatus identity) {
        Objects.requireNonNull(identity, "identity 不能为 null（未知身份不得当作已确认）");
        if (claim == null) {
            return new Admission(false, "claim_missing");
        }
        if (identity == ClaimIdentityStatus.PENDING_IDENTITY) {
            return new Admission(false, "identity_pending");
        }
        if (claim.isDeleted()) {
            return new Admission(false, "claim_deleted");
        }
        if (!claim.isVerified()) {
            return new Admission(false, "not_verified");
        }
        return new Admission(true, "admitted");
    }

    /** 便捷判定。 */
    public static boolean admissible(Claim claim, ClaimIdentityStatus identity) {
        return evaluate(claim, identity).admitted();
    }

    /**
     * 准入结果。
     *
     * @param admitted   是否准入
     * @param reasonCode 原因码（{@code admitted} 表示通过）
     */
    public record Admission(boolean admitted, String reasonCode) {
    }
}
