package com.jobpilot.application.service;

import java.util.List;

import com.jobpilot.application.domain.ApplicationVersionKind;

/**
 * 材料生成器接口（E.6-B1-b 结构化契约）。
 *
 * <h2>契约（结构性消除自由文本通道）</h2>
 * <ul>
 *   <li><b>生成器不产出任何文本</b>：返回类型 {@link Selection} 只含 Claim ID
 *       有序集合——不存在可由生成器任意提供并直接入库的 content、greeting、
 *       footer、标题或任何自由文本字段（由 record 类型系统保证）；</li>
 *   <li><b>事实原文由服务端掌握</b>：{@link Slot} 只携带服务端准入的 Claim
 *       身份与类别，不含文本；最终材料文本由
 *       {@code MaterialContentAssembler}（服务端固定骨架）从已通过
 *       D-1/D-2/pending 准入的 Claim 原文确定性组装；</li>
 *   <li><b>确定性</b>：同输入 + 同 generatorId → 同选择顺序（便于测试与追溯）；</li>
 *   <li><b>如实声明</b>：{@link #generatorId()} 标识实现来源
 *       （local-template-v1 = 规则模板，非大模型；真实模型实现另行如实标注）；</li>
 *   <li><b>不调用外部服务</b>（真实模型接入为独立后续阶段，NOT_CONFIGURED 如实标注）。</li>
 * </ul>
 *
 * <p>调用方（{@code MaterialGenerationService}）对选择结果做独立校验
 * （非空、无重复、每个 Claim ID ∈ 服务端分配集合）——不因生成器
 * "按构造正确"而豁免校验；未知/跨用户/重复/过期 Claim 一律 fail-closed。
 * 一条事实槽位对应一条 Claim（多 Claim 合并不在本阶段放宽）。
 */
public interface MaterialGenerator {

    /** 生成器标识（写入版本 generator 字段：generation:<id>）。 */
    String generatorId();

    /**
     * 选择参与材料的事实槽位及其顺序（实现只决定"选哪些、什么顺序"）。
     *
     * <p>文本由服务端从 Claim 原文构造；返回的每个 Claim ID 必须来自入参
     * {@code slots}（服务端分配集合）。
     *
     * <p><b>userId（E.6-B1-c）</b>：可信用户标识，由服务层从认证上下文取得后
     * 显式传入，仅用于内部 AI 服务调用的 HMAC 签名（AI 侧据此信任身份）。
     * 生成器<b>不得</b>从请求体/请求头/查询参数获取身份，也不得把它写入任何材料内容；
     * 本地实现忽略该参数（无出站调用）。
     */
    Selection selectFacts(long userId, ApplicationVersionKind kind, List<Slot> slots);

    /** 候选事实槽位：只有服务端准入的 Claim 身份与类别，无文本。 */
    record Slot(String claimId, String category) {
    }

    /** 选择结果：Claim ID 有序集合（服务端将逐一校验归属与唯一性）。 */
    record Selection(List<String> orderedClaimIds) {
    }
}
