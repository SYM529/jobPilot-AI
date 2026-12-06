package com.jobpilot.claim.domain;

/**
 * 事实族的身份状态（{@code pending_identity} 规则，system-architecture L327 / claims-verifier L109）。
 *
 * <p><b>为什么这是领域枚举而不是数据库列</b>：冻结设计明确说明
 * 「family 及其状态——含身份待定——是已确认的业务设计概念，其数据库承载
 * <b>尚未进入 DDL 规格</b>，由后续修订批次引入；本条为业务规则表述，
 * 不表示相关字段已存在」（{@code phase-d-system-architecture.md} L327）。
 * 因此本阶段**不新增列、不发明表**，而是把状态作为显式入参交给准入策略：
 * 谁提供它由 {@code ClaimFamilyIdentityRegistry} 决定（当前为配置承载，见实现说明）。
 *
 * <p><b>规则</b>：{@link #PENDING_IDENTITY} 的事实族，其下<b>任何版本</b>的 Claim
 * 都不得进入正常事实验证、匹配与生成流程——不得用文本相似度、模型置信度、
 * 调用参数或人工标签绕过（claims-verifier L109）。
 */
public enum ClaimIdentityStatus {

    /** 身份已确认：该族事实可以按正常流程消费（仍需 Claim 自身 verified）。 */
    CONFIRMED("confirmed"),

    /** 身份待定：整族排除，走独立的身份核验流程。 */
    PENDING_IDENTITY("pending_identity");

    private final String apiValue;

    ClaimIdentityStatus(String apiValue) {
        this.apiValue = apiValue;
    }

    public String apiValue() {
        return apiValue;
    }

    /** 是否允许正常消费。 */
    public boolean allowsNormalConsumption() {
        return this == CONFIRMED;
    }
}
