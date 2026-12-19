package com.jobpilot.application.service;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;

import com.jobpilot.application.domain.ApplicationVersionKind;

/**
 * 服务端材料内容组装器（E.6-B1-b）。
 *
 * <h2>职责：content 全文由服务端确定性组装</h2>
 * <ul>
 *   <li><b>固定模板骨架</b>：标题、称谓、开场/结尾、占位、footer 全部由本类
 *       持有——生成器（含未来真实模型实现）<b>无任何正文输出通道</b>，
 *       E.6-B1-a2 审计发现的自由文本边界缺口由此结构性消除；</li>
 *   <li><b>事实文本只来自服务端</b>：输入 {@link StatedFact} 的 text 由
 *       {@code MaterialGenerationService} 从已通过 D-1/D-2/pending 准入的
 *       Claim <b>原文</b>构造——生成器不提供、也不能改写 Claim 内容；</li>
 *   <li><b>content 与引用同源</b>：输出 {@link Assembled} 同时携带
 *       content 与实际陈述的 claimId 有序集合——refs 由同一份数据构造，
 *       每条事实都对应引用、每个引用都实际出现在 content 中；</li>
 *   <li><b>占位文本</b>：缺失类别输出明确「（待补充…）」行——占位不属于
 *       事实，不进入 {@code statedClaimIds}，不创建引用；</li>
 *   <li><b>固定模板文本不含个人事实</b>：骨架只含称谓/目标职位（来自服务端
 *       DB 的 job 字段）/类别名/固定话术，无任何经历、年限、业绩描述；</li>
 *   <li><b>确定性</b>：同输入 → 同输出。</li>
 * </ul>
 */
public class MaterialContentAssembler {

    /** 类别固定排序（与 LocalTemplateMaterialGenerator.CATEGORY_ORDER 一致）。 */
    private static final List<String> CATEGORY_ORDER = List.of(
            "skill", "experience", "project", "education", "achievement", "certification");

    /** 服务端构造的事实（文本 = Claim 原文，由调用方从准入结果取得）。 */
    public record StatedFact(String claimId, String category, String text) {
    }

    /** 组装结果：content 与实际陈述的 claimId 有序集合（同源）。 */
    public record Assembled(String content, List<String> statedClaimIds) {
    }

    /**
     * 组装最终材料。
     *
     * @param orderedFacts 服务端已验证、按最终顺序排列的事实（顺序由生成器
     *                     选择经服务端校验后确定；GREETING 只陈述首条）
     */
    public Assembled assemble(
            ApplicationVersionKind kind, String jobTitle, String company,
            List<StatedFact> orderedFacts) {
        return assemble(kind, jobTitle, company, orderedFacts, null);
    }

    /**
     * 组装最终材料（REPLY 可携带用户提供的 HR 消息原文）。
     *
     * <p><b>HR 消息是不可信输入</b>：只用于"是否附上安全确认语"这一判断，
     * 其文本<b>绝不进入 content</b>——不转述、不引用、不回显，避免把 HR 的
     * 指令性文本反射进材料（提示注入）或伪造出 HR 未说过的内容。
     * 材料正文仍只由固定骨架 + 已确认 Claim 原文组成。
     */
    public Assembled assemble(
            ApplicationVersionKind kind, String jobTitle, String company,
            List<StatedFact> orderedFacts, String hrMessage) {
        Objects.requireNonNull(kind, "kind 不能为 null");
        List<StatedFact> facts = orderedFacts == null ? List.of() : orderedFacts;
        return switch (kind) {
            case RESUME -> renderResume(jobTitle, company, facts);
            case COVER -> renderCover(jobTitle, company, facts);
            case GREETING -> renderGreeting(jobTitle, company, facts);
            case REPLY -> renderReply(jobTitle, company, facts, hrMessage);
        };
    }

    private static String targetLine(String jobTitle, String company) {
        return "目标职位：" + jobTitle + (company == null || company.isBlank()
                ? "" : "（" + company + "）");
    }

    private static String footer() {
        return "——本材料由规则模板生成（local-template-v1，非大模型），请人工审核修改后使用。";
    }

    private static MaterialContentAssembler.Assembled renderResume(
            String jobTitle, String company, List<StatedFact> facts) {
        StringBuilder out = new StringBuilder();
        out.append(targetLine(jobTitle, company)).append("\n\n");
        List<String> stated = new ArrayList<>();
        for (String category : CATEGORY_ORDER) {
            List<StatedFact> group = facts.stream()
                    .filter(fact -> fact.category().equals(category)).toList();
            if (group.isEmpty()) {
                // 占位行：非事实陈述，不进入 stated、不创建引用
                out.append("（待补充：暂无已确认的").append(sectionLabel(category)).append("）\n");
                continue;
            }
            out.append("【").append(sectionLabel(category)).append("】\n");
            for (StatedFact fact : group) {
                out.append("- ").append(fact.text()).append("\n");
                stated.add(fact.claimId());
            }
            out.append("\n");
        }
        if (facts.isEmpty()) {
            out.append("（待补充：暂无可引用的已确认事实）\n\n");
        }
        out.append(footer());
        return new MaterialContentAssembler.Assembled(out.toString(), List.copyOf(stated));
    }

    private static MaterialContentAssembler.Assembled renderCover(
            String jobTitle, String company, List<StatedFact> facts) {
        StringBuilder out = new StringBuilder();
        out.append("尊敬的招聘负责人：\n\n");
        out.append("本人希望应聘")
                .append(targetLine(jobTitle, company).replace("目标职位：", ""))
                .append("岗位。以下为本人可核验的背景信息：\n\n");
        List<String> stated = new ArrayList<>();
        if (facts.isEmpty()) {
            out.append("（待补充：暂无可引用的已确认事实）\n\n");
        } else {
            for (StatedFact fact : facts) {
                out.append("- ").append(fact.text()).append("\n");
                stated.add(fact.claimId());
            }
            out.append("\n");
        }
        out.append("以上信息以本人确认的事实记录为准，具体细节可进一步沟通。\n");
        out.append(footer());
        return new MaterialContentAssembler.Assembled(out.toString(), List.copyOf(stated));
    }

    private static MaterialContentAssembler.Assembled renderGreeting(
            String jobTitle, String company, List<StatedFact> facts) {
        StringBuilder out = new StringBuilder();
        out.append("您好，我对")
                .append(targetLine(jobTitle, company).replace("目标职位：", ""))
                .append("岗位很感兴趣。");
        List<String> stated;
        if (facts.isEmpty()) {
            out.append("（待补充：暂无可引用的已确认事实）");
            stated = List.of();
        } else {
            // greeting 只陈述首条事实：stated 也只含首条（content 与引用同源）
            out.append(facts.get(0).text()).append("。");
            if (facts.size() > 1) {
                out.append("另有 ").append(facts.size() - 1).append(" 项可核验背景，详见简历材料。");
            }
            stated = List.of(facts.get(0).claimId());
        }
        out.append("期待进一步沟通。").append(footer());
        return new MaterialContentAssembler.Assembled(out.toString(), stated);
    }

    private static MaterialContentAssembler.Assembled renderReply(
            String jobTitle, String company, List<StatedFact> facts, String hrMessage) {
        StringBuilder out = new StringBuilder();
        out.append("感谢您的回复。关于")
                .append(targetLine(jobTitle, company).replace("目标职位：", ""))
                .append("岗位：\n");
        if (hrMessage != null && !hrMessage.isBlank()) {
            // HR 消息是不可信输入：只确认收到，绝不回显/转述原文（防注入、防伪造）
            out.append("已收到您的最新消息。以下内容根据本人已确认的事实整理，"
                    + "未逐字引用您的原始消息：\n");
        }
        List<String> stated = new ArrayList<>();
        if (facts.isEmpty()) {
            out.append("（待补充：暂无可引用的已确认事实）\n");
        } else {
            for (StatedFact fact : facts) {
                out.append("- ").append(fact.text()).append("\n");
                stated.add(fact.claimId());
            }
        }
        out.append("如需补充材料请告知，我会及时提供。").append(footer());
        return new MaterialContentAssembler.Assembled(out.toString(), List.copyOf(stated));
    }

    /**
     * JD 定向优化版简历：事实原文逐字保留，仅重排 + 追加独立标注行/摘要块。
     *
     * <p><b>标注与事实分离</b>：命中标注以独立行输出（前缀 {@code [命中JD]}），
     * 不拼进 {@code StatedFact.text}——content 中的事实行仍逐字等于 Claim 原文，
     * refs 与 statedClaimIds 仍同源，锚点校验不受影响。
     *
     * @param orderedFacts 已按 JD 命中度重排的事实（文本 = Claim 原文）
     * @param annotations  claimId → 命中标注（来自既有匹配报告，非新算法）
     * @param summaryBlock 匹配摘要块（来自既有匹配报告）
     */
    public Assembled assembleJdTailored(
            String jobTitle, String company, List<StatedFact> orderedFacts,
            Map<String, JdTailoringService.HitAnnotation> annotations,
            String summaryBlock) {
        Objects.requireNonNull(annotations, "annotations 不能为 null");
        List<StatedFact> facts = orderedFacts == null ? List.of() : orderedFacts;
        StringBuilder out = new StringBuilder();
        out.append(targetLine(jobTitle, company)).append("\n\n");
        if (summaryBlock != null && !summaryBlock.isBlank()) {
            out.append(summaryBlock).append("\n");
        }
        out.append("【按 JD 相关度排列的已确认事实（原文逐字引用，标注非事实正文）】\n");
        List<String> stated = new ArrayList<>();
        if (facts.isEmpty()) {
            out.append("（待补充：暂无可引用的已确认事实）\n\n");
        }
        for (StatedFact fact : facts) {
            out.append("- ").append(fact.text()).append("\n");
            stated.add(fact.claimId());
            JdTailoringService.HitAnnotation ann = annotations.get(fact.claimId());
            if (ann != null && (!ann.matchedKeywords().isEmpty() || !ann.requirementIds().isEmpty())) {
                out.append("  [命中JD] 要求 ").append(String.join(", ", ann.requirementIds()))
                        .append("；关键词 ").append(String.join(", ", ann.matchedKeywords())).append("\n");
            }
        }
        out.append("\n").append(footer());
        return new Assembled(out.toString(), List.copyOf(stated));
    }

    private static String sectionLabel(String category) {
        return switch (category) {
            case "skill" -> "专业技能";
            case "experience" -> "工作与实习经历";
            case "project" -> "项目经历";
            case "education" -> "教育背景";
            case "achievement" -> "成果与荣誉";
            case "certification" -> "证书与资质";
            default -> "其他";
        };
    }
}
