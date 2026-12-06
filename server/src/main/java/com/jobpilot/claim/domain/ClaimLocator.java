package com.jobpilot.claim.domain;

/**
 * 证据在原文中的定位四要素（{@code claim_evidence.locator} 的 JSON 结构）。
 *
 * <p>四要素键名冻结为 {@code page / paragraph / char_start / char_end}
 * （ddl-spec §6.2 讨论的候选方案 L-B 即以这四个键为准）。
 *
 * <p><b>关于 {@code page} 为什么可空</b>：ddl-spec Q-25 明确把"是否允许 page 为 null
 * （PDF 无页码场景）"列为<b>待裁决</b>。本实现因此<b>不替用户决定</b>：
 * 允许 {@code page = null}，但**要求 char 区间必须真实可用**——
 * 一致性校验（{@code evidence_text} 必须等于原文该区间）只依赖 char 区间，
 * 所以即使 page 为空也不会削弱可核验性。若 Q-25 裁决 page 必填，
 * 只需把本类的校验升级为"非空"，其余代码不受影响。
 *
 * <p><b>关于 {@code paragraph} 的基数（E.9-R1 正式裁决）</b>：段落序号采用
 * <b>1-based</b>——第一段为 {@code 1}，每遇到一个换行符段落序号加 1。
 * 历史上曾按 0-based 实现，<b>已按裁决统一改为 1-based</b>：0 与负数一律拒绝，
 * 避免"第 0 段"这种不存在的段落被当作有效定位。
 *
 * <p><b>关于 {@code paragraph} 可空（E.9-R2 正式裁决）</b>：{@code paragraph}
 * 允许为 {@code null}（表示该证据无法可靠归属到具体段落，例如后续真实模型
 * 只给出字符区间），但<b>键必须存在</b>——"缺键"与"显式 null"含义不同：
 * 缺键是结构不完整（拒绝），显式 null 是"已知无法确定段落"（接受）。
 * 绝不允许把 {@code null} 静默折算成 {@code 0} 或 {@code 1}。
 *
 * <p>{@code page} 与 {@code paragraph} <b>各自独立校验</b>：两者的可空性与
 * 范围规则互不套用（例如不存在"page 为空则 paragraph 必须为空"这类耦合）。
 *
 * @param page      页码（从 1 开始；{@code null} = 该文种无页码概念，Q-25 待决）
 * @param paragraph 段落序号（<b>从 1 开始</b>，按换行切分；{@code null} = 无法确定段落）
 * @param charStart 字符起始偏移（含）
 * @param charEnd   字符结束偏移（不含）
 */
public record ClaimLocator(
        Integer page,
        Integer paragraph,
        int charStart,
        int charEnd) {

    public ClaimLocator {
        if (page != null && page < 1) {
            throw new IllegalArgumentException("page 若存在必须从 1 开始");
        }
        // E.9-R1：1-based；0 是历史上 0-based 实现的第一段，现已不合法
        if (paragraph != null && paragraph < 1) {
            throw new IllegalArgumentException("paragraph 若存在必须从 1 开始（1-based，0 与负数非法）");
        }
        if (charStart < 0) {
            throw new IllegalArgumentException("charStart 不能为负");
        }
        if (charEnd <= charStart) {
            throw new IllegalArgumentException("charEnd 必须大于 charStart（空区间不是证据）");
        }
    }

    /** 区间长度是否与给定文本一致（逐字校验的第一步）。 */
    public boolean matchesLengthOf(String text) {
        return text != null && charEnd - charStart == text.length();
    }
}
