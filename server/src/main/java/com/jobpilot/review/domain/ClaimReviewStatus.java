package com.jobpilot.review.domain;

/**
 * 人工复核状态（E.20-F）。
 *
 * <h2>三个值的含义（不得混用）</h2>
 * <ul>
 *   <li>{@link #PENDING}：已发起复核，尚未给出结论；</li>
 *   <li>{@link #REVIEWED}：用户<b>已完成人工查看</b>，仅表示"看过了"，
 *       <b>不表示材料已修复</b>；</li>
 *   <li>{@link #NEEDS_UPDATE}：用户<b>人工判断</b>该材料需要更新，
 *       <b>不表示系统已更新材料</b>。</li>
 * </ul>
 *
 * <p><b>与审批的关系</b>：复核与审批是两条独立流程。本枚举不改变
 * {@code approvals.status}，也不改变 {@code applications.status}；
 * 提交复核结论不会撤销、作废或消费任何审批。
 *
 * <p><b>与事实状态的关系</b>：本枚举不是 {@code claims.verification_status}
 * （verified / needs_review / rejected），两者不可互相替代——
 * 前者描述"材料要不要改"，后者描述"事实本身是否已被用户确认"。
 */
public enum ClaimReviewStatus {

    /** 待人工复核。 */
    PENDING("pending"),

    /** 人工复核完成（只是看过，不代表修复）。 */
    REVIEWED("reviewed"),

    /** 人工判断材料需要更新（不代表系统已更新）。 */
    NEEDS_UPDATE("needs_update");

    private final String dbValue;

    ClaimReviewStatus(String dbValue) {
        this.dbValue = dbValue;
    }

    public String dbValue() {
        return dbValue;
    }

    /** 是否为"待处理"状态（只有 PENDING 算未完成）。 */
    public boolean isOpen() {
        return this == PENDING;
    }

    /** 严格解析：未知值抛异常，不做容错（未知状态必须显式暴露）。 */
    public static ClaimReviewStatus fromDbValue(String value) {
        if (value == null) {
            throw new IllegalArgumentException("复核状态不能为 null");
        }
        for (ClaimReviewStatus status : values()) {
            if (status.dbValue.equals(value)) {
                return status;
            }
        }
        throw new IllegalArgumentException("未知的复核状态：" + value);
    }
}
