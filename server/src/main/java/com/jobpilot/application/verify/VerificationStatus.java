package com.jobpilot.application.verify;

/**
 * 材料核验三态（phase-d-claims-verifier §3.3，冻结三值，不得增删）。
 *
 * <ul>
 *   <li>{@link #PASSED}：程序检查无 error、语义无 must_fix、无 unverified；</li>
 *   <li>{@link #NEEDS_REVIEW}：存在 unverified / warning / minor 或语义 uncertain，
 *       进入人工审核，<b>不自动通过</b>；</li>
 *   <li>{@link #FAILED}：程序检查有 error 或语义 must_fix，需退回重新生成。</li>
 * </ul>
 *
 * <p>核验只读：不修改任何 Claim、不写审批、不改变版本状态。
 */
public enum VerificationStatus {

    /** 通过：程序与语义均未发现问题。 */
    PASSED("passed"),

    /** 需人工审核：存在无法自动确认的内容。 */
    NEEDS_REVIEW("needs_review"),

    /** 失败：存在可证实的错误，必须退回生成。 */
    FAILED("failed");

    private final String dbValue;

    VerificationStatus(String dbValue) {
        this.dbValue = dbValue;
    }

    public String dbValue() {
        return dbValue;
    }
}
