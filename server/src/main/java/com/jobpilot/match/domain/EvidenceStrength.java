package com.jobpilot.match.domain;

/**
 * 证据强度（E.4-B）。
 *
 * <p>解决的问题：E.4-A 里"关键词出现在简历里"就直接判 {@code matched}，
 * 于是"参与过 Kafka 项目"与"精通 Kafka"在报告中完全等价。本枚举把
 * **文本里的程度线索**显式化，让判定能区分"提及 / 了解 / 熟悉 / 精通"。
 *
 * <p><b>它仍然只是文本规则</b>：不做语义理解、不推断真实能力。
 * 它只回答"这句话里的措辞表示什么程度"，不回答"这个人到底会不会"。
 *
 * <p>等级用于比较：{@code 证据等级 ≥ 要求等级} 才算满足要求。
 */
public enum EvidenceStrength {

    /** 没有出现（或只出现在否定语境）。 */
    NONE(0, "none"),

    /** 出现但没有任何程度/角色线索（如技能清单里的一个词）。 */
    BARE(1, "mention_only"),

    /** 弱线索：了解 / 接触 / 初步 / 入门。 */
    WEAK(2, "weak"),

    /** 中线索：熟悉 / 使用 / 参与 / 开发 / 实现 / 维护。 */
    MEDIUM(3, "medium"),

    /** 强线索：精通 / 熟练掌握 / 主导 / 独立负责 / 架构 / N 年。 */
    STRONG(4, "strong");

    private final int rank;

    private final String apiValue;

    EvidenceStrength(int rank, String apiValue) {
        this.rank = rank;
        this.apiValue = apiValue;
    }

    public int rank() {
        return rank;
    }

    public String apiValue() {
        return apiValue;
    }

    /** 是否达到"可用于支撑结论"的门槛（中及以上）。 */
    public boolean isUsable() {
        return rank >= MEDIUM.rank;
    }

    /** 是否只是"提及"级别的弱证据。 */
    public boolean isMentionOnly() {
        return this == BARE || this == WEAK;
    }

    public boolean atLeast(EvidenceStrength other) {
        return rank >= other.rank;
    }

    /** 取较高者（用于同一关键词多行出现时归并）。 */
    public EvidenceStrength max(EvidenceStrength other) {
        return other == null || other.rank <= rank ? this : other;
    }

    /** 取较低者（用于"多个关键词取最弱"的保守判定）。 */
    public EvidenceStrength min(EvidenceStrength other) {
        return other == null || other.rank >= rank ? this : other;
    }
}
