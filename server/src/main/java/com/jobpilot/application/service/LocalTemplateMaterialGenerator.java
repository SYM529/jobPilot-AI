package com.jobpilot.application.service;

import java.util.Comparator;
import java.util.List;
import java.util.Objects;

import com.jobpilot.application.domain.ApplicationVersionKind;

/**
 * 本地确定性生成器（E.6-B1-b 结构化契约，**D8 已批准**）。
 *
 * <p><b>能力声明（必须如实理解与对外标注）</b>：这是**规则模板生成器**
 * （{@value #GENERATOR_ID}），**不是大模型（LLM）**——真实模型能力为
 * {@code NOT_CONFIGURED}，本类不调用任何外部服务。后续接入已授权模型时
 * 由同一 {@link MaterialGenerator} 接口的另一实现替换。
 *
 * <h2>职责（E.6-B1-b 收窄）</h2>
 * <ul>
 *   <li><b>只做槽位选择与排序</b>：按类别固定序（skill → experience →
 *       project → education → achievement → certification）+ 类别内
 *       claimId 字典序输出<b>全部</b>候选槽位——确定性来源；</li>
 *   <li><b>不产出任何文本</b>：最终材料的标题、称谓、占位、footer 与事实行
 *       全部由服务端 {@code MaterialContentAssembler} 固定骨架组装
 *       （本地模板的文本能力已整体迁入服务端，本类零文本输出）；</li>
 *   <li>不解析职位描述要求，绝不把 JD 要求改写成用户已具备的能力。</li>
 * </ul>
 */
public class LocalTemplateMaterialGenerator implements MaterialGenerator {

    public static final String GENERATOR_ID = "local-template-v1";

    /** 类别固定排序（确定性来源之一；未列出的类别排最后，按 claimId 序）。 */
    public static final List<String> CATEGORY_ORDER = List.of(
            "skill", "experience", "project", "education", "achievement", "certification");

    @Override
    public String generatorId() {
        return GENERATOR_ID;
    }

    @Override
    public MaterialGenerator.Selection selectFacts(
            long userId, ApplicationVersionKind kind, List<MaterialGenerator.Slot> slots) {
        // userId 仅用于 AI 服务签名场景；本地实现无出站调用，不读取、不记录
        Objects.requireNonNull(kind, "kind 不能为 null");
        List<String> ordered = (slots == null ? List.<MaterialGenerator.Slot>of() : slots)
                .stream()
                .filter(Objects::nonNull)
                .sorted(Comparator
                        .comparingInt((MaterialGenerator.Slot slot) ->
                                categoryRank(slot.category()))
                        .thenComparing(MaterialGenerator.Slot::claimId))
                .map(MaterialGenerator.Slot::claimId)
                .toList();
        return new MaterialGenerator.Selection(ordered);
    }

    private static int categoryRank(String category) {
        int index = CATEGORY_ORDER.indexOf(category);
        return index < 0 ? CATEGORY_ORDER.size() : index;
    }
}
