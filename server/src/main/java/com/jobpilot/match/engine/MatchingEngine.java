package com.jobpilot.match.engine;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.EnumMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import com.jobpilot.match.domain.DimensionScore;
import com.jobpilot.match.domain.EvidenceExcerpt;
import com.jobpilot.match.domain.EvidenceStrength;
import com.jobpilot.match.domain.JobRequirement;
import com.jobpilot.match.domain.MatchDimension;
import com.jobpilot.match.domain.MatchReport;
import com.jobpilot.match.domain.MatchSummary;
import com.jobpilot.match.domain.MatchVerdict;
import com.jobpilot.match.domain.MatchWeights;
import com.jobpilot.match.domain.RequirementCategory;
import com.jobpilot.match.domain.RequirementMatch;
import com.jobpilot.match.fact.ResumeEvidenceBundle;

/**
 * 确定性匹配引擎（E.4-A 初版；E.4-B 补强）。
 *
 * <p><b>它是什么</b>：一组可复现、可单测的规则，把"职位要求列表"与"简历原文证据"
 * 逐条比对，产出带解释与证据的判定；再按维度聚合成分数。
 *
 * <p><b>E.4-B 的三处收紧</b>：
 * <ol>
 *   <li><b>关键词出现 ≠ 满足要求</b>：先识别证据强度（{@link EvidenceStrength}：
 *       提及 / 了解 / 熟悉·参与 / 精通·主导），再与要求本身的强度比较；
 *       仅"提及"或"了解"一律不判 {@code matched}；</li>
 *   <li><b>分数可空</b>：没有任何可评估要求时 {@code scoreTotal = null}（无法计算），
 *       不伪造 0 分或 100 分；</li>
 *   <li><b>分数与证据覆盖并排</b>：{@link MatchSummary} 提供五类计数与覆盖率。</li>
 * </ol>
 *
 * <p><b>它不是什么</b>：
 * <ul>
 *   <li>不是语义理解——只做关键词/程度词/年限/学历的确定性判定；</li>
 *   <li>不是能力评估——"精通 Kubernetes"写进简历不等于会；</li>
 *   <li>不是事实核验——本类只对**给定的证据包**做判定：证据包来自简历原文
 *       （{@code evidenceSource=resume_text}）还是来自事实层
 *       （{@code evidenceSource=claims}），由 {@link ResumeEvidenceBundle} 自己声明，
 *       引擎<b>原样写入报告</b>，不猜、不硬编码（E.10-A 修正）。</li>
 * </ul>
 *
 * <p><b>两条硬约束</b>：
 * <ol>
 *   <li><b>缺证据 ≠ 不具备</b>：找不到证据判 {@code insufficient_evidence}；
 *       只有明确相反陈述才 {@code not_matched}；</li>
 *   <li><b>证据必须逐字</b>：所有证据都是简历版本原文的行片段，偏移可直接核对。</li>
 * </ol>
 */
public class MatchingEngine {

    /** 规则版本（调整判定逻辑必须递增）。E.4-B 引入证据强度，故从 rules-mvp-1 升到 2。 */
    public static final String MODEL_VERSION = "rules-mvp-2";

    /** 报告结构版本（E.4-B 增加 summary、scoreTotal 可空）。 */
    public static final String REPORT_VERSION = "e4b-1";

    /** 职责类关键词覆盖率门槛：达到即视为"职责相关"。 */
    private static final double RESPONSIBILITY_MATCH_THRESHOLD = 0.6;

    /** 经验年限"部分满足"的下限比例（要求 5 年、简历 4 年 ⇒ partially）。 */
    private static final double EXPERIENCE_PARTIAL_RATIO = 0.7;

    /** 单条要求最多引用的证据条数。 */
    private static final int MAX_EVIDENCE_PER_REQUIREMENT = 3;

    private static final Pattern YEARS_PATTERN = Pattern.compile("(\\d{1,2})\\s*(?:年|years?)");

    /** 否定表述（"不熟悉 X"、"未使用过 X"）。 */
    private static final Pattern NEGATION_PATTERN = Pattern.compile(
            "不熟悉|不掌握|未使用|没有使用|没做过|未曾|无相关经验|不具备|不涉及|不会|未接触");

    /** 要求本身表达"精通级"（需要强证据才可判满足）。 */
    private static final Pattern REQUIREMENT_MASTERY = Pattern.compile(
            "精通|熟练掌握|熟练运用|深入理解|深入掌握|专家级|资深");

    /** 要求本身表达"负责/主导"（参与类证据不足以判满足）。 */
    private static final Pattern REQUIREMENT_OWNERSHIP = Pattern.compile(
            "主导|独立负责|负责|牵头|owner", Pattern.CASE_INSENSITIVE);

    /** 证据中的强线索。 */
    private static final Pattern STRONG_MARKER = Pattern.compile(
            "精通|熟练掌握|熟练运用|深入理解|深入掌握|专家|主导|独立负责|独立完成|牵头|架构设计"
                    + "|\\d+\\s*年|\\d+\\s*years?");

    /** 证据中的中线索。 */
    private static final Pattern MEDIUM_MARKER = Pattern.compile(
            "熟悉|掌握|使用|运用|开发|设计|实现|搭建|建设|维护|落地|上线|参与|项目|经验|实践|编写|优化|重构");

    /** 证据中的弱线索。 */
    private static final Pattern WEAK_MARKER = Pattern.compile(
            "了解|接触|听说|初步|入门|简单|浅显|学习|自学|课程");

    private static final Map<String, Integer> EDUCATION_RANKS = Map.of(
            "博士", 5, "硕士", 4, "研究生", 4, "本科", 3, "学士", 3,
            "大专", 2, "专科", 2, "中专", 1, "高中", 0);

    private final MatchWeights weights;

    public MatchingEngine(MatchWeights weights) {
        this.weights = weights;
    }

    /**
     * 计算匹配报告。
     *
     * @throws IllegalArgumentException 要求列表为空（无法产出有明细的报告）
     */
    public MatchReport evaluate(MatchContext context) {
        if (context.requirements().isEmpty()) {
            throw new IllegalArgumentException("职位要求为空，无法生成匹配报告");
        }

        List<RequirementMatch> results = new ArrayList<>();
        for (JobRequirement requirement : context.requirements()) {
            results.add(evaluateOne(requirement, context.evidence()));
        }

        Map<MatchDimension, List<RequirementMatch>> grouped = new EnumMap<>(MatchDimension.class);
        for (RequirementMatch result : results) {
            grouped.computeIfAbsent(result.dimension(), key -> new ArrayList<>()).add(result);
        }

        List<DimensionScore> dimensions = new ArrayList<>();
        for (MatchDimension dimension : MatchDimension.values()) {
            dimensions.add(scoreDimension(
                    dimension, grouped.getOrDefault(dimension, List.of())));
        }

        MatchSummary summary = MatchSummary.from(results);
        BigDecimal scoreTotal = summary.evaluatedRequirements() == 0
                ? null
                : MatchReport.roundScore(computeTotal(dimensions));
        // 聚合规则独立为 OverallVerdictAggregator（E.4-B 裁决：可重算、确定、不掩盖冲突）
        MatchVerdict overall = OverallVerdictAggregator.aggregate(results, summary);

        return new MatchReport(
                REPORT_VERSION,
                context.resumeId(),
                context.resumeVersionId(),
                context.resumeVersionNo(),
                context.jobId(),
                context.jobUpdatedAt(),
                context.jdTextHash(),
                weights.version(),
                MODEL_VERSION,
                scoreTotal,
                overall,
                summary.evidenceCoverage(),
                summary,
                dimensions,
                results,
                buildGaps(results),
                buildRecommendations(results, summary),
                // E.10-A：来源标签由证据包声明（claims 模式曾被打成 resume_text）
                context.evidence().evidenceSource());
    }

    // ------------------------------------------------------------------
    // 单条判定
    // ------------------------------------------------------------------

    private RequirementMatch evaluateOne(JobRequirement requirement, ResumeEvidenceBundle evidence) {
        if (requirement.uncertain()) {
            return result(requirement, MatchVerdict.INSUFFICIENT_EVIDENCE,
                    "extractor_uncertain",
                    "该行未能结构化（提取器标记为不确定），不参与评分。原文：" + excerpt(requirement),
                    List.of(), requirement.keywords(), List.of());
        }
        if (evidence.isEmpty()) {
            return result(requirement, MatchVerdict.INSUFFICIENT_EVIDENCE,
                    "resume_has_no_text",
                    "简历版本没有可用文本，无法判断该要求。",
                    List.of(), requirement.keywords(), List.of());
        }
        return switch (requirement.category()) {
            case SKILL -> evaluateSkill(requirement, evidence);
            case EXPERIENCE -> evaluateExperience(requirement, evidence);
            case EDUCATION -> evaluateEducation(requirement, evidence);
            case LOCATION -> evaluateLocation(requirement, evidence);
            case RESPONSIBILITY, OTHER -> evaluateResponsibility(requirement, evidence);
        };
    }

    /**
     * 技能判定（E.4-B 核心修正）。
     *
     * <p>不再"出现关键词即 matched"：先求每个关键词的证据强度，再与要求强度比较；
     * 弱证据只能得到 {@code partially_matched} 或 {@code insufficient_evidence}。
     */
    private RequirementMatch evaluateSkill(JobRequirement requirement, ResumeEvidenceBundle evidence) {
        List<String> keywords = requirement.keywords();
        if (keywords.isEmpty()) {
            return result(requirement, MatchVerdict.INSUFFICIENT_EVIDENCE, "requirement_has_no_keyword",
                    "该要求没有可判定的技能关键词，无法自动比对。", List.of(), List.of(), List.of());
        }

        Set<String> supported = new LinkedHashSet<>();
        List<String> missing = new ArrayList<>();
        List<String> negated = new ArrayList<>();
        List<EvidenceExcerpt> hits = new ArrayList<>();
        EvidenceStrength weakest = EvidenceStrength.STRONG;

        for (String keyword : keywords) {
            Inspection inspection = inspect(evidence, keyword);
            if (inspection.strength() != EvidenceStrength.NONE || !inspection.positiveHits().isEmpty()) {
                supported.add(keyword);
                hits.addAll(inspection.positiveHits());
                weakest = weakest.min(inspection.strength());
            }
            if (inspection.negated()) {
                negated.add(keyword);
                hits.addAll(inspection.negativeHits());
            }
            if (inspection.strength() == EvidenceStrength.NONE && !inspection.negated()) {
                missing.add(keyword);
            }
        }

        if (!supported.isEmpty() && !negated.isEmpty()) {
            return result(requirement, MatchVerdict.CONFLICTING_EVIDENCE,
                    "keyword_both_positive_and_negative",
                    "简历中同时出现肯定与否定表述（" + String.join("、", supported)
                            + " 与 " + String.join("、", negated)
                            + "）。系统不会替你选择其中一条作为事实，需人工确认。",
                    List.copyOf(supported), missing, hits);
        }
        if (supported.isEmpty() && !negated.isEmpty()) {
            return result(requirement, MatchVerdict.NOT_MATCHED, "keyword_negated",
                    "简历明确写出不具备：" + String.join("、", negated) + "。",
                    List.of(), missing, hits);
        }
        if (supported.isEmpty()) {
            return result(requirement, MatchVerdict.INSUFFICIENT_EVIDENCE, "keyword_not_found",
                    "简历原文中未出现关键词（" + String.join("、", keywords)
                            + "）。这只代表没有找到证据，不代表不具备。",
                    List.of(), missing, List.of());
        }

        String strengthLabel = weakest.apiValue();
        if (!missing.isEmpty()) {
            return result(requirement, MatchVerdict.PARTIALLY_MATCHED, "keyword_partially_found",
                    "要求中的关键词只命中一部分：已出现 " + String.join("、", supported)
                            + "（证据强度 " + strengthLabel + "）；未出现 " + String.join("、", missing) + "。",
                    List.copyOf(supported), missing, hits);
        }

        // 只"提及"或"了解"：不足以支撑任何满足结论
        if (weakest.isMentionOnly()) {
            return result(requirement, MatchVerdict.INSUFFICIENT_EVIDENCE, "keyword_mentioned_only",
                    "关键词在简历中出现，但措辞只到「" + strengthLabel
                            + "」级别（提及/了解），不足以证明满足该要求。",
                    List.copyOf(supported), missing, hits);
        }

        EvidenceStrength required = requiredStrength(requirement.rawText());
        if (!weakest.atLeast(required)) {
            return result(requirement, MatchVerdict.PARTIALLY_MATCHED, "requirement_degree_higher",
                    "职位要求「" + required.apiValue() + "」，简历证据只到「" + strengthLabel
                            + "」级别；程度不足，不判为满足。",
                    List.copyOf(supported), missing, hits);
        }

        if (REQUIREMENT_OWNERSHIP.matcher(requirement.rawText()).find()
                && !hasOwnershipEvidence(evidence, keywords)) {
            return result(requirement, MatchVerdict.PARTIALLY_MATCHED, "role_scope_limited",
                    "职位要求负责/主导该项工作，简历只体现参与或使用，不能等同于独立负责。",
                    List.copyOf(supported), missing, hits);
        }

        return result(requirement, MatchVerdict.MATCHED, "keyword_supported",
                "简历原文提供「" + strengthLabel + "」级证据（" + String.join("、", supported)
                        + "），达到要求强度；这是文本证据，不代表已验证的能力水平。",
                List.copyOf(supported), missing, hits);
    }

    private RequirementMatch evaluateExperience(
            JobRequirement requirement, ResumeEvidenceBundle evidence) {
        Integer required = requirement.yearsRequired();
        if (required == null) {
            return result(requirement, MatchVerdict.INSUFFICIENT_EVIDENCE, "requirement_has_no_years",
                    "该要求没有给出明确年限，无法量化比对。", List.of(), List.of(), List.of());
        }
        Integer actual = resumeYears(evidence);
        if (actual == null) {
            return result(requirement, MatchVerdict.INSUFFICIENT_EVIDENCE, "resume_has_no_years",
                    "简历中没有出现可识别的年限陈述（这是证据缺失，不是经验不足）。",
                    List.of(), List.of(), List.of());
        }
        List<EvidenceExcerpt> hits = findYearEvidence(evidence);
        if (actual >= required) {
            return result(requirement, MatchVerdict.MATCHED, "years_satisfied",
                    "简历出现 " + actual + " 年经验陈述，要求 " + required + " 年。",
                    List.of(), List.of(), hits);
        }
        if (actual >= required * EXPERIENCE_PARTIAL_RATIO) {
            return result(requirement, MatchVerdict.PARTIALLY_MATCHED, "years_partially",
                    "简历出现 " + actual + " 年经验陈述，要求 " + required + " 年，接近但未达到。",
                    List.of(), List.of(), hits);
        }
        return result(requirement, MatchVerdict.NOT_MATCHED, "years_insufficient",
                "简历明确写出 " + actual + " 年经验，低于要求的 " + required + " 年。",
                List.of(), List.of(), hits);
    }

    private RequirementMatch evaluateEducation(
            JobRequirement requirement, ResumeEvidenceBundle evidence) {
        Integer requiredRank = educationRank(requirement.educationLevel());
        if (requiredRank == null) {
            return result(requirement, MatchVerdict.INSUFFICIENT_EVIDENCE, "requirement_has_no_education",
                    "该要求没有明确的学历限定。", List.of(), List.of(), List.of());
        }
        Integer actualRank = resumeEducationRank(evidence);
        List<EvidenceExcerpt> hits = findEducationEvidence(evidence);
        if (actualRank == null) {
            return result(requirement, MatchVerdict.INSUFFICIENT_EVIDENCE, "resume_has_no_education",
                    "简历中没有出现学历陈述（证据缺失，不代表学历不符）。",
                    List.of(), List.of(), List.of());
        }
        if (actualRank >= requiredRank) {
            return result(requirement, MatchVerdict.MATCHED, "education_satisfied",
                    "简历学历达到要求（要求 " + requirement.educationLevel() + "）。",
                    List.of(), List.of(), hits);
        }
        return result(requirement, MatchVerdict.NOT_MATCHED, "education_insufficient",
                "简历学历低于要求（要求 " + requirement.educationLevel() + "）。",
                List.of(), List.of(), hits);
    }

    private RequirementMatch evaluateLocation(
            JobRequirement requirement, ResumeEvidenceBundle evidence) {
        List<String> keywords = requirement.keywords();
        if (keywords.isEmpty()) {
            return result(requirement, MatchVerdict.INSUFFICIENT_EVIDENCE, "requirement_has_no_location",
                    "该要求没有可判定的地点关键词。", List.of(), List.of(), List.of());
        }
        List<String> matched = new ArrayList<>();
        List<String> missing = new ArrayList<>();
        List<EvidenceExcerpt> hits = new ArrayList<>();
        for (String keyword : keywords) {
            Inspection inspection = inspect(evidence, keyword);
            if (inspection.strength() == EvidenceStrength.NONE && inspection.positiveHits().isEmpty()) {
                missing.add(keyword);
            } else {
                matched.add(keyword);
                hits.addAll(inspection.positiveHits());
            }
        }
        if (matched.isEmpty()) {
            return result(requirement, MatchVerdict.INSUFFICIENT_EVIDENCE, "location_not_found",
                    "简历中未出现地点：" + String.join("、", keywords)
                            + "。工作地点通常在沟通中确认，不能据此判定不符合。",
                    matched, missing, List.of());
        }
        return result(requirement, MatchVerdict.MATCHED, "location_found",
                "简历中出现地点：" + String.join("、", matched) + "。",
                matched, missing, hits);
    }

    /**
     * 职责判定（E.4-B 修正）：只有"熟悉/参与"级及以上证据才算覆盖，纯提及不计。
     */
    private RequirementMatch evaluateResponsibility(
            JobRequirement requirement, ResumeEvidenceBundle evidence) {
        List<String> keywords = requirement.keywords();
        if (keywords.isEmpty()) {
            return result(requirement, MatchVerdict.INSUFFICIENT_EVIDENCE, "responsibility_has_no_keyword",
                    "该条没有可判定的技术关键词（职责匹配只覆盖可识别技能词）。",
                    List.of(), List.of(), List.of());
        }
        List<String> covered = new ArrayList<>();
        List<String> missing = new ArrayList<>();
        List<EvidenceExcerpt> hits = new ArrayList<>();
        for (String keyword : keywords) {
            Inspection inspection = inspect(evidence, keyword);
            if (inspection.strength().isUsable()) {
                covered.add(keyword);
                hits.addAll(inspection.positiveHits());
            } else {
                missing.add(keyword);
            }
        }
        double ratio = (double) covered.size() / keywords.size();
        if (covered.isEmpty()) {
            return result(requirement, MatchVerdict.INSUFFICIENT_EVIDENCE, "responsibility_no_evidence",
                    "简历中与该职责相关的关键词只到提及/了解级别或未出现（"
                            + String.join("、", keywords) + "），不足以判断是否做过。",
                    covered, missing, List.of());
        }
        if (ratio >= RESPONSIBILITY_MATCH_THRESHOLD) {
            return result(requirement, MatchVerdict.MATCHED, "responsibility_covered",
                    "简历以可用强度覆盖该职责的主要关键词：" + String.join("、", covered) + "。",
                    covered, missing, hits);
        }
        return result(requirement, MatchVerdict.PARTIALLY_MATCHED, "responsibility_partially_covered",
                "简历只覆盖部分关键词：" + String.join("、", covered)
                        + "；未达到可用强度或未出现：" + String.join("、", missing) + "。",
                covered, missing, hits);
    }

    // ------------------------------------------------------------------
    // 证据强度识别
    // ------------------------------------------------------------------

    /**
     * 单个关键词的检索结果。
     *
     * @param strength     最高证据强度（否定语境不计入）
     * @param negated      是否出现否定表述
     * @param positiveHits 正向证据行
     * @param negativeHits 否定证据行
     */
    record Inspection(
            EvidenceStrength strength,
            boolean negated,
            List<EvidenceExcerpt> positiveHits,
            List<EvidenceExcerpt> negativeHits) {
    }

    /**
     * 检索关键词并识别证据强度。
     *
     * <p>按句子片段（以 {@code ，,。；;} 与换行为界，**不含顿号**——顿号通常只是同一句里的并列）
     * 判断"这句话在说什么程度"：
     * <ul>
     *   <li>片段里关键词前 12 字符出现否定词 → 记为否定证据；</li>
     *   <li>否则按强/中/弱线索词判定强度，无线索即"仅提及"。</li>
     * </ul>
     * 同一关键词多处出现取**最高**强度（有利于用户，但不会越过"提及即匹配"的红线：
     * 只要最高仍只到提及/了解，就判证据不足）。
     */
    static Inspection inspect(ResumeEvidenceBundle evidence, String keyword) {
        EvidenceStrength best = EvidenceStrength.NONE;
        boolean negated = false;
        List<EvidenceExcerpt> positiveHits = new ArrayList<>();
        List<EvidenceExcerpt> negativeHits = new ArrayList<>();

        for (EvidenceExcerpt excerpt : evidence.excerpts()) {
            if (!containsKeyword(excerpt.text(), keyword)) {
                continue;
            }
            boolean linePositive = false;
            boolean lineNegative = false;
            for (Chunk chunk : chunks(excerpt.text())) {
                if (!containsKeyword(chunk.text(), keyword)) {
                    continue;
                }
                int position = indexOfKeyword(chunk.text(), keyword);
                int from = Math.max(0, position - 12);
                String prefix = chunk.text().substring(from, Math.max(position, 0));
                if (NEGATION_PATTERN.matcher(prefix).find()) {
                    lineNegative = true;
                    negated = true;
                    continue;
                }
                linePositive = true;
                best = best.max(strengthOf(chunk.text()));
            }
            if (linePositive) {
                positiveHits.add(excerpt);
            }
            if (lineNegative) {
                negativeHits.add(excerpt);
            }
        }
        return new Inspection(best, negated, positiveHits, negativeHits);
    }

    /** 片段强度：按线索词判断，无线索 = 仅提及。 */
    static EvidenceStrength strengthOf(String chunk) {
        if (STRONG_MARKER.matcher(chunk).find()) {
            return EvidenceStrength.STRONG;
        }
        if (MEDIUM_MARKER.matcher(chunk).find()) {
            return EvidenceStrength.MEDIUM;
        }
        if (WEAK_MARKER.matcher(chunk).find()) {
            return EvidenceStrength.WEAK;
        }
        return EvidenceStrength.BARE;
    }

    /** 要求本身表达的强度（精通级 / 一般要求）。 */
    static EvidenceStrength requiredStrength(String requirementText) {
        return REQUIREMENT_MASTERY.matcher(requirementText).find()
                ? EvidenceStrength.STRONG
                : EvidenceStrength.MEDIUM;
    }

    /** 简历里是否出现"负责/主导"类措辞（用于区分"参与"与"独立负责"）。 */
    private static boolean hasOwnershipEvidence(ResumeEvidenceBundle evidence, List<String> keywords) {
        for (EvidenceExcerpt excerpt : evidence.excerpts()) {
            if (REQUIREMENT_OWNERSHIP.matcher(excerpt.text()).find()
                    && keywords.stream().anyMatch(keyword -> containsKeyword(excerpt.text(), keyword))) {
                return true;
            }
        }
        return false;
    }

    /** 句子片段（含起始偏移，便于将来精确引用）。 */
    private record Chunk(String text, int startOffset) {
    }

    private static List<Chunk> chunks(String line) {
        List<Chunk> chunks = new ArrayList<>();
        int start = 0;
        for (int index = 0; index < line.length(); index++) {
            char current = line.charAt(index);
            if (current == '，' || current == ',' || current == '。' || current == '；'
                    || current == ';' || current == '\n') {
                if (index > start) {
                    chunks.add(new Chunk(line.substring(start, index), start));
                }
                start = index + 1;
            }
        }
        if (start < line.length()) {
            chunks.add(new Chunk(line.substring(start), start));
        }
        return chunks;
    }

    // ------------------------------------------------------------------
    // 维度聚合
    // ------------------------------------------------------------------

    private DimensionScore scoreDimension(MatchDimension dimension, List<RequirementMatch> items) {
        double weight = weights.weightOf(dimension);

        if (dimension == MatchDimension.EVIDENCE_QUALITY) {
            int withEvidence = (int) items.stream()
                    .filter(item -> !item.evidence().isEmpty())
                    .count();
            int total = items.size();
            Double score = total == 0 ? null : (double) withEvidence / total;
            return new DimensionScore(dimension, score, weight,
                    withEvidence, total, withEvidence, 0, 0, total - withEvidence, 0);
        }

        int matched = count(items, MatchVerdict.MATCHED);
        int partially = count(items, MatchVerdict.PARTIALLY_MATCHED);
        int notMatched = count(items, MatchVerdict.NOT_MATCHED);
        int insufficient = count(items, MatchVerdict.INSUFFICIENT_EVIDENCE);
        int conflicting = count(items, MatchVerdict.CONFLICTING_EVIDENCE);
        int rated = matched + partially + notMatched;

        Double score = rated == 0 ? null : (double) (matched + partially * 0.5) / rated;
        return new DimensionScore(dimension, score, weight, rated, items.size(),
                matched, partially, notMatched, insufficient, conflicting);
    }

    /**
     * 总分 = 有权重维度的加权平均（对"有已评级条目"的维度重新归一化）× 100。
     *
     * <p>没有已评级条目的维度不参与——"简历没写"不该被扣分。
     * 全部维度都没有已评级条目时此方法返回 0，但调用方用 {@code null} 替代
     * （见 {@link #evaluate}：宁可"无法计算"也不给假分数）。
     */
    private double computeTotal(List<DimensionScore> dimensions) {
        double weighted = 0;
        double weightSum = 0;
        for (DimensionScore dimension : dimensions) {
            if (dimension.score() == null) {
                continue;
            }
            weighted += dimension.score() * dimension.weight();
            weightSum += dimension.weight();
        }
        return weightSum <= 0 ? 0 : weighted / weightSum * 100.0;
    }

    // ------------------------------------------------------------------
    // 缺口与建议
    // ------------------------------------------------------------------

    private List<String> buildGaps(List<RequirementMatch> results) {
        List<String> gaps = new ArrayList<>();
        for (RequirementMatch result : results) {
            if (result.verdict() == MatchVerdict.MATCHED) {
                continue;
            }
            String label = "【" + categoryLabel(result.requirement().category()) + "】";
            String text = trim(result.requirement().normalizedText(), 80);
            gaps.add(label + text + " → " + verdictLabel(result.verdict()) + "：" + result.explanation());
            if (gaps.size() >= 20) {
                gaps.add("（其余缺口已省略，见逐条明细）");
                break;
            }
        }
        return gaps;
    }

    /**
     * 改进建议。只给"如何补证"的建议，不给"如何编造"的建议。
     */
    private List<String> buildRecommendations(List<RequirementMatch> results, MatchSummary summary) {
        List<String> recommendations = new ArrayList<>();
        if (summary.insufficientEvidenceCount() > 0) {
            recommendations.add(
                    "有 " + summary.insufficientEvidenceCount()
                            + " 条要求没有可用证据（未出现、仅提及或仅了解）：若你确实具备相关经历，"
                            + "建议补充可核验的具体做法与结果；不要为通过筛选而虚构未发生的经历。");
        }
        long missingKeywords = results.stream()
                .flatMap(result -> result.missingKeywords().stream())
                .distinct()
                .count();
        if (missingKeywords > 0) {
            recommendations.add(
                    "有 " + missingKeywords + " 个要求关键词未在简历原文中达到可用强度（未达到 ≠ 不具备）；"
                            + "如确有相关经历，可补充对应项目背景与产出。");
        }
        if (summary.matchedCount() > 0) {
            recommendations.add(
                    "已评估的 " + summary.evaluatedRequirements() + " 条要求中 " + summary.matchedCount()
                            + " 条提供了达到要求强度的原文证据；证据强度基于简历措辞，"
                            + "不代表已经过事实核验。");
        }
        if (summary.notMatchedCount() > 0) {
            recommendations.add(
                    "存在明确不满足的条件（年限/学历/否定表述）：优先考虑匹配度更高的职位，"
                            + "或如实呈现可折算的相关经历。");
        }
        if (summary.conflictingEvidenceCount() > 0) {
            recommendations.add(
                    "简历中同一项能力出现相互矛盾的表述：请核对并统一口径；系统不会替你判定哪条为真。");
        }
        if (recommendations.isEmpty()) {
            recommendations.add("未发现明显缺口；建议投递前核对工作地点、薪资与到岗时间。");
        }
        return recommendations;
    }

    // ------------------------------------------------------------------
    // 文本检索
    // ------------------------------------------------------------------

    /** 关键词是否出现（ASCII 用词边界，中文用子串）。 */
    static boolean containsKeyword(String text, String keyword) {
        return indexOfKeyword(text, keyword) >= 0;
    }

    /** 关键词首次出现的下标（大小写不敏感；ASCII 用词边界）。 */
    static int indexOfKeyword(String text, String keyword) {
        if (text == null || keyword == null || keyword.isBlank()) {
            return -1;
        }
        String lowerText = text.toLowerCase(Locale.ROOT);
        String lowerKeyword = keyword.toLowerCase(Locale.ROOT);
        if (lowerKeyword.chars().allMatch(code -> code < 128)) {
            Pattern pattern = Pattern.compile(
                    "(?<![a-z0-9+#.])" + Pattern.quote(lowerKeyword) + "(?![a-z0-9+#])");
            Matcher matcher = pattern.matcher(lowerText);
            return matcher.find() ? matcher.start() : -1;
        }
        return lowerText.indexOf(lowerKeyword);
    }

    private Integer resumeYears(ResumeEvidenceBundle evidence) {
        Integer max = null;
        Matcher matcher = YEARS_PATTERN.matcher(evidence.fullText());
        while (matcher.find()) {
            int value = Integer.parseInt(matcher.group(1));
            if (value > 0 && value <= 60 && (max == null || value > max)) {
                max = value;
            }
        }
        return max;
    }

    private List<EvidenceExcerpt> findYearEvidence(ResumeEvidenceBundle evidence) {
        List<EvidenceExcerpt> hits = new ArrayList<>();
        for (EvidenceExcerpt excerpt : evidence.excerpts()) {
            if (YEARS_PATTERN.matcher(excerpt.text()).find()) {
                hits.add(excerpt);
                if (hits.size() >= MAX_EVIDENCE_PER_REQUIREMENT) {
                    break;
                }
            }
        }
        return hits;
    }

    private Integer resumeEducationRank(ResumeEvidenceBundle evidence) {
        Integer rank = null;
        for (EvidenceExcerpt excerpt : evidence.excerpts()) {
            for (Map.Entry<String, Integer> entry : EDUCATION_RANKS.entrySet()) {
                if (excerpt.text().contains(entry.getKey())
                        && (rank == null || entry.getValue() > rank)) {
                    rank = entry.getValue();
                }
            }
        }
        return rank;
    }

    private List<EvidenceExcerpt> findEducationEvidence(ResumeEvidenceBundle evidence) {
        List<EvidenceExcerpt> hits = new ArrayList<>();
        for (EvidenceExcerpt excerpt : evidence.excerpts()) {
            for (String keyword : EDUCATION_RANKS.keySet()) {
                if (excerpt.text().contains(keyword)) {
                    hits.add(excerpt);
                    break;
                }
            }
            if (hits.size() >= MAX_EVIDENCE_PER_REQUIREMENT) {
                break;
            }
        }
        return hits;
    }

    private static Integer educationRank(String level) {
        if (level == null || level.isBlank()) {
            return null;
        }
        return EDUCATION_RANKS.get(level.trim());
    }

    // ------------------------------------------------------------------
    // 辅助
    // ------------------------------------------------------------------

    private static RequirementMatch result(
            JobRequirement requirement,
            MatchVerdict verdict,
            String reasonCode,
            String explanation,
            List<String> matchedKeywords,
            List<String> missingKeywords,
            List<EvidenceExcerpt> evidence) {
        List<EvidenceExcerpt> limited = new ArrayList<>();
        for (EvidenceExcerpt excerpt : evidence) {
            if (limited.size() >= MAX_EVIDENCE_PER_REQUIREMENT) {
                break;
            }
            boolean duplicate = limited.stream().anyMatch(existing ->
                    Objects.equals(existing.startOffset(), excerpt.startOffset())
                            && Objects.equals(existing.endOffset(), excerpt.endOffset()));
            if (!duplicate) {
                limited.add(excerpt);
            }
        }
        return new RequirementMatch(
                requirement,
                MatchDimension.of(requirement.category()),
                verdict,
                explanation,
                reasonCode,
                matchedKeywords == null ? List.of() : matchedKeywords,
                missingKeywords == null ? List.of() : missingKeywords,
                limited);
    }

    private static int count(List<RequirementMatch> items, MatchVerdict verdict) {
        return (int) items.stream().filter(item -> item.verdict() == verdict).count();
    }

    private static String excerpt(JobRequirement requirement) {
        return trim(requirement.rawText(), 120);
    }

    private static String trim(String value, int max) {
        if (value == null) {
            return "";
        }
        String text = value.strip();
        return text.length() <= max ? text : text.substring(0, max) + "…";
    }

    private static String categoryLabel(RequirementCategory category) {
        return switch (category) {
            case SKILL -> "技能";
            case EXPERIENCE -> "经验";
            case EDUCATION -> "学历";
            case LOCATION -> "地点";
            case RESPONSIBILITY -> "职责";
            case OTHER -> "其他";
        };
    }

    private static String verdictLabel(MatchVerdict verdict) {
        return switch (verdict) {
            case MATCHED -> "已满足";
            case PARTIALLY_MATCHED -> "部分满足";
            case NOT_MATCHED -> "不满足";
            case INSUFFICIENT_EVIDENCE -> "证据不足";
            case CONFLICTING_EVIDENCE -> "证据冲突";
        };
    }

    /**
     * 计算输入（把"数据库读到的数据"与"算法"解耦，便于纯单元测试）。
     */
    public record MatchContext(
            long resumeId,
            long resumeVersionId,
            int resumeVersionNo,
            long jobId,
            Instant jobUpdatedAt,
            String jdTextHash,
            ResumeEvidenceBundle evidence,
            List<JobRequirement> requirements) {

        public MatchContext {
            requirements = requirements == null ? List.of() : List.copyOf(requirements);
        }
    }

    /** 供测试与报告使用：按维度分组的顺序稳定（枚举声明顺序）。 */
    public static List<MatchDimension> dimensionOrder() {
        return List.of(MatchDimension.values());
    }

    /** 便于按维度查找（报告展示用）。 */
    public static Map<MatchDimension, DimensionScore> index(List<DimensionScore> dimensions) {
        Map<MatchDimension, DimensionScore> map = new LinkedHashMap<>();
        dimensions.stream()
                .sorted(Comparator.comparing(score -> score.dimension().ordinal()))
                .forEach(score -> map.put(score.dimension(), score));
        return map;
    }
}
