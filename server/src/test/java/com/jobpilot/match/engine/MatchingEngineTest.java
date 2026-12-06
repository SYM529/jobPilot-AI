package com.jobpilot.match.engine;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Instant;
import java.util.List;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import com.jobpilot.match.domain.DimensionScore;
import com.jobpilot.match.domain.EvidenceStrength;
import com.jobpilot.match.domain.JobRequirement;
import com.jobpilot.match.domain.MatchDimension;
import com.jobpilot.match.domain.MatchReport;
import com.jobpilot.match.domain.MatchSummary;
import com.jobpilot.match.domain.MatchVerdict;
import com.jobpilot.match.domain.MatchWeights;
import com.jobpilot.match.domain.RequirementCategory;
import com.jobpilot.match.domain.RequirementLevel;
import com.jobpilot.match.domain.RequirementMatch;
import com.jobpilot.match.fact.ResumeEvidenceBundle;

/**
 * 匹配引擎测试（E.4-A 初版；E.4-B 按"证据强度"语义重写）。
 *
 * <p>本测试类的核心职责是**锁死判定语义**：
 * <ul>
 *   <li>关键词出现 ≠ 满足要求（提及/了解 → 证据不足；熟悉/参与 → 视要求强度）；</li>
 *   <li>缺证据 ≠ 不具备（不足项不进分母，但计入覆盖率）；</li>
 *   <li>没有任何可评估要求时，分数必须是 {@code null} 而不是 0；</li>
 *   <li>每条已评估结论都必须带逐字证据。</li>
 * </ul>
 */
class MatchingEngineTest {

    /** 分数上限常量（BigDecimal 断言用）。 */
    private static final java.math.BigDecimal MAX_SCORE = new java.math.BigDecimal("100");

    /** 冲突用例专用 JD（片段必须逐字出现在原文里）。 */
    private static final String CONFLICT_JD = """
            任职要求：
            1. 5 年以上后端开发经验
            2. 熟悉 Kubernetes
            """;

    private static final String JD = """
            任职要求：
            1. 熟悉 Java 与 Spring Boot
            2. 精通 MySQL
            3. 5 年以上后端开发经验
            4. 本科及以上学历
            5. 工作地点：重庆
            加分项：
            6. 了解 Kubernetes
            岗位职责：
            7. 负责高并发交易系统的设计与开发
            8. 熟悉 Kafka
            """;

    /** 强证据（N 年 / 主导）与中证据（熟悉）混合的简历。 */
    private static final String RESUME = """
            张三
            本科 计算机科学与技术
            6 年 Java 后端开发经验，熟悉 Spring Boot、MySQL
            主导过高并发交易系统的设计与开发
            """;

    private final MatchingEngine engine = new MatchingEngine(MatchWeights.mvpDefault());

    // ------------------------------------------------------------------
    // 证据强度（E.4-B 新增）
    // ------------------------------------------------------------------

    @Test
    @DisplayName("强度识别：N 年/主导 → strong；熟悉/参与 → medium；了解 → weak；裸词 → mention_only")
    void strengthClassification() {
        assertThat(MatchingEngine.strengthOf("6 年 Java 后端开发经验")).isEqualTo(EvidenceStrength.STRONG);
        assertThat(MatchingEngine.strengthOf("主导过交易系统重构")).isEqualTo(EvidenceStrength.STRONG);
        assertThat(MatchingEngine.strengthOf("熟悉 Spring Boot")).isEqualTo(EvidenceStrength.MEDIUM);
        assertThat(MatchingEngine.strengthOf("参与过支付网关开发")).isEqualTo(EvidenceStrength.MEDIUM);
        assertThat(MatchingEngine.strengthOf("了解 Kubernetes")).isEqualTo(EvidenceStrength.WEAK);
        assertThat(MatchingEngine.strengthOf("Kafka")).isEqualTo(EvidenceStrength.BARE);
    }

    @Test
    @DisplayName("要求强度：'精通 X' 要求 strong，其余默认 medium")
    void requiredStrengthClassification() {
        assertThat(MatchingEngine.requiredStrength("精通 MySQL")).isEqualTo(EvidenceStrength.STRONG);
        assertThat(MatchingEngine.requiredStrength("熟悉 Java")).isEqualTo(EvidenceStrength.MEDIUM);
        assertThat(MatchingEngine.requiredStrength("Java")).isEqualTo(EvidenceStrength.MEDIUM);
    }

    @Test
    @DisplayName("仅提及关键词（技能清单里的裸词）→ 证据不足，绝不判 matched")
    void bareMention_isInsufficient() {
        MatchReport report = engine.evaluate(context(
                ResumeEvidenceBundle.of(1, 11, 1, "技能：\nKubernetes"),
                List.of(requirement(JD, "了解 Kubernetes", RequirementCategory.SKILL,
                        RequirementLevel.PREFERRED, List.of("kubernetes"), null, null, false))));

        RequirementMatch match = report.requirements().get(0);
        assertThat(match.verdict()).isEqualTo(MatchVerdict.INSUFFICIENT_EVIDENCE);
        assertThat(match.reasonCode()).isEqualTo("keyword_mentioned_only");
    }

    @Test
    @DisplayName("仅'了解'某项技能 → 证据不足（了解 ≠ 掌握）")
    void weakMention_isInsufficient() {
        MatchReport report = engine.evaluate(context(
                ResumeEvidenceBundle.of(1, 11, 1, "了解 Kubernetes 的基本概念"),
                List.of(requirement(JD, "了解 Kubernetes", RequirementCategory.SKILL,
                        RequirementLevel.REQUIRED, List.of("kubernetes"), null, null, false))));

        assertThat(report.requirements().get(0).verdict())
                .isEqualTo(MatchVerdict.INSUFFICIENT_EVIDENCE);
        assertThat(report.requirements().get(0).explanation()).contains("提及");
    }

    @Test
    @DisplayName("要求'精通'而简历只到'熟悉' → 部分满足（程度不足）")
    void requirementDegreeHigher_isPartial() {
        MatchReport report = evaluate(List.of(
                requirement(JD, "精通 MySQL", RequirementCategory.SKILL,
                        RequirementLevel.REQUIRED, List.of("mysql"), null, null, false)));

        RequirementMatch match = report.requirements().get(0);
        assertThat(match.verdict()).isEqualTo(MatchVerdict.PARTIALLY_MATCHED);
        assertThat(match.reasonCode()).isEqualTo("requirement_degree_higher");
    }

    @Test
    @DisplayName("要求'负责'而简历只体现'参与' → 部分满足（参与 ≠ 独立负责）")
    void ownershipVsParticipation_isPartial() {
        MatchReport report = engine.evaluate(context(
                ResumeEvidenceBundle.of(1, 11, 1, "参与过 Kafka 消息平台的建设"),
                List.of(requirement(JD, "负责高并发交易系统的设计与开发", RequirementCategory.SKILL,
                        RequirementLevel.REQUIRED, List.of("kafka"), null, null, false))));

        RequirementMatch match = report.requirements().get(0);
        assertThat(match.verdict()).isEqualTo(MatchVerdict.PARTIALLY_MATCHED);
        assertThat(match.reasonCode()).isEqualTo("role_scope_limited");
    }

    // ------------------------------------------------------------------
    // 五值判定
    // ------------------------------------------------------------------

    @Test
    @DisplayName("强度达标的技能：matched，且证据是简历原文逐字片段")
    void skillMatched_hasVerbatimEvidence() {
        MatchReport report = evaluate(List.of(
                requirement(JD, "熟悉 Java 与 Spring Boot", RequirementCategory.SKILL,
                        RequirementLevel.REQUIRED, List.of("java", "spring boot"), null, null, false)));

        RequirementMatch match = report.requirements().get(0);
        assertThat(match.verdict()).isEqualTo(MatchVerdict.MATCHED);
        assertThat(match.evidence()).isNotEmpty();
        for (var excerpt : match.evidence()) {
            assertThat(RESUME.substring(excerpt.startOffset(), excerpt.endOffset()))
                    .isEqualTo(excerpt.text());
        }
    }

    @Test
    @DisplayName("关键词完全没出现 → 证据不足（不是 not_matched）")
    void skillNotFound_isInsufficientNotNegative() {
        MatchReport report = evaluate(List.of(
                requirement(JD, "了解 Kubernetes", RequirementCategory.SKILL,
                        RequirementLevel.PREFERRED, List.of("kubernetes"), null, null, false)));

        RequirementMatch match = report.requirements().get(0);
        assertThat(match.verdict()).isEqualTo(MatchVerdict.INSUFFICIENT_EVIDENCE);
        assertThat(match.reasonCode()).isEqualTo("keyword_not_found");
        assertThat(match.explanation()).contains("不代表不具备");
        assertThat(match.evidence()).isEmpty();
    }

    @Test
    @DisplayName("简历明确写不具备 → not_matched（这才是相反证据）")
    void skillNegated_isNotMatched() {
        MatchReport report = engine.evaluate(context(
                ResumeEvidenceBundle.of(1, 11, 1, "本人不熟悉 Kubernetes，未在生产使用过"),
                List.of(requirement(JD, "了解 Kubernetes", RequirementCategory.SKILL,
                        RequirementLevel.PREFERRED, List.of("kubernetes"), null, null, false))));

        assertThat(report.requirements().get(0).verdict()).isEqualTo(MatchVerdict.NOT_MATCHED);
        assertThat(report.requirements().get(0).reasonCode()).isEqualTo("keyword_negated");
    }

    @Test
    @DisplayName("肯定与否定并存 → conflicting_evidence，且双方证据都保留")
    void skillBothPolarities_isConflicting() {
        MatchReport report = engine.evaluate(context(
                ResumeEvidenceBundle.of(1, 11, 1,
                        "熟悉 Kafka\n不熟悉 Kafka Streams 的高级用法，Kafka 只做过简单消费"),
                List.of(requirement(JD, "熟悉 Kafka", RequirementCategory.SKILL,
                        RequirementLevel.REQUIRED, List.of("kafka"), null, null, false))));

        RequirementMatch match = report.requirements().get(0);
        assertThat(match.verdict()).isEqualTo(MatchVerdict.CONFLICTING_EVIDENCE);
        assertThat(match.evidence()).isNotEmpty();
        assertThat(match.explanation()).contains("不会替你选择");
    }

    @Test
    @DisplayName("多关键词只命中一部分 → partially_matched 并列出缺失关键词")
    void skillPartialListsMissingKeywords() {
        MatchReport report = evaluate(List.of(
                requirement(JD, "熟悉 Java 与 Spring Boot", RequirementCategory.SKILL,
                        RequirementLevel.REQUIRED,
                        List.of("java", "spring boot", "redis"), null, null, false)));

        RequirementMatch match = report.requirements().get(0);
        assertThat(match.verdict()).isEqualTo(MatchVerdict.PARTIALLY_MATCHED);
        assertThat(match.missingKeywords()).contains("redis");
        assertThat(match.matchedKeywords()).contains("java", "spring boot");
    }

    @Test
    @DisplayName("关键词边界：java 不命中 javascript")
    void keywordBoundary() {
        assertThat(MatchingEngine.containsKeyword("熟悉 javascript 与 node.js", "java")).isFalse();
        assertThat(MatchingEngine.containsKeyword("熟悉 Java 与 node.js", "java")).isTrue();
    }

    // ------------------------------------------------------------------
    // 经验 / 学历 / 地点 / 职责
    // ------------------------------------------------------------------

    @Test
    @DisplayName("经验：6 年 ≥ 5 年 → matched；4 年 → partial；2 年 → not_matched；无陈述 → insufficient")
    void experienceVerdicts() {
        RequirementMatch ok = evaluate(List.of(
                requirement(JD, "5 年以上后端开发经验", RequirementCategory.EXPERIENCE,
                        RequirementLevel.REQUIRED, List.of(), 5, null, false))).requirements().get(0);
        assertThat(ok.verdict()).isEqualTo(MatchVerdict.MATCHED);

        RequirementMatch partial = engine.evaluate(context(
                ResumeEvidenceBundle.of(1, 11, 1, "4 年后端开发经验"),
                List.of(requirement(JD, "5 年以上后端开发经验", RequirementCategory.EXPERIENCE,
                        RequirementLevel.REQUIRED, List.of(), 5, null, false)))).requirements().get(0);
        assertThat(partial.verdict()).isEqualTo(MatchVerdict.PARTIALLY_MATCHED);

        RequirementMatch no = engine.evaluate(context(
                ResumeEvidenceBundle.of(1, 11, 1, "2 年后端开发经验"),
                List.of(requirement(JD, "5 年以上后端开发经验", RequirementCategory.EXPERIENCE,
                        RequirementLevel.REQUIRED, List.of(), 5, null, false)))).requirements().get(0);
        assertThat(no.verdict()).isEqualTo(MatchVerdict.NOT_MATCHED);

        RequirementMatch missing = engine.evaluate(context(
                ResumeEvidenceBundle.of(1, 11, 1, "做过后端开发，负责订单服务"),
                List.of(requirement(JD, "5 年以上后端开发经验", RequirementCategory.EXPERIENCE,
                        RequirementLevel.REQUIRED, List.of(), 5, null, false)))).requirements().get(0);
        assertThat(missing.verdict()).isEqualTo(MatchVerdict.INSUFFICIENT_EVIDENCE);
        assertThat(missing.reasonCode()).isEqualTo("resume_has_no_years");
    }

    @Test
    @DisplayName("学历：达到 → matched；低于 → not_matched；无陈述 → insufficient")
    void educationVerdicts() {
        assertThat(evaluate(List.of(
                requirement(JD, "本科及以上学历", RequirementCategory.EDUCATION,
                        RequirementLevel.REQUIRED, List.of(), null, "本科", false)))
                .requirements().get(0).verdict()).isEqualTo(MatchVerdict.MATCHED);

        assertThat(evaluate(List.of(
                requirement(JD, "本科及以上学历", RequirementCategory.EDUCATION,
                        RequirementLevel.REQUIRED, List.of(), null, "硕士", false)))
                .requirements().get(0).verdict()).isEqualTo(MatchVerdict.NOT_MATCHED);

        assertThat(engine.evaluate(context(
                ResumeEvidenceBundle.of(1, 11, 1, "多年后端开发经验"),
                List.of(requirement(JD, "本科及以上学历", RequirementCategory.EDUCATION,
                        RequirementLevel.REQUIRED, List.of(), null, "本科", false))))
                .requirements().get(0).verdict()).isEqualTo(MatchVerdict.INSUFFICIENT_EVIDENCE);
    }

    @Test
    @DisplayName("地点：简历未出现该城市 → 证据不足（地点通常线下确认）")
    void locationMissing_isInsufficient() {
        MatchReport report = engine.evaluate(context(
                ResumeEvidenceBundle.of(1, 11, 1, "常驻成都"),
                List.of(requirement(JD, "工作地点：重庆", RequirementCategory.LOCATION,
                        RequirementLevel.REQUIRED, List.of("重庆"), null, null, false))));

        assertThat(report.requirements().get(0).verdict())
                .isEqualTo(MatchVerdict.INSUFFICIENT_EVIDENCE);
        assertThat(report.requirements().get(0).explanation()).contains("沟通中确认");
    }

    @Test
    @DisplayName("职责：仅提及不计入覆盖；可用强度覆盖率达门槛 → matched")
    void responsibilityRequiresUsableStrength() {
        MatchReport weak = engine.evaluate(context(
                ResumeEvidenceBundle.of(1, 11, 1, "高并发"),
                List.of(requirement(JD, "负责高并发交易系统的设计与开发", RequirementCategory.RESPONSIBILITY,
                        RequirementLevel.UNSPECIFIED, List.of("高并发"), null, null, false))));
        assertThat(weak.requirements().get(0).verdict())
                .isEqualTo(MatchVerdict.INSUFFICIENT_EVIDENCE);

        MatchReport strong = evaluate(List.of(
                requirement(JD, "负责高并发交易系统的设计与开发", RequirementCategory.RESPONSIBILITY,
                        RequirementLevel.UNSPECIFIED, List.of("高并发"), null, null, false)));
        assertThat(strong.requirements().get(0).verdict()).isEqualTo(MatchVerdict.MATCHED);
    }

    @Test
    @DisplayName("提取器标记 uncertain → 不参与评分，判定证据不足")
    void uncertainRequirement_isInsufficient() {
        MatchReport report = evaluate(List.of(
                requirement(JD, "工作地点：重庆", RequirementCategory.OTHER,
                        RequirementLevel.UNSPECIFIED, List.of(), null, null, true)));

        assertThat(report.requirements().get(0).verdict())
                .isEqualTo(MatchVerdict.INSUFFICIENT_EVIDENCE);
        assertThat(report.requirements().get(0).reasonCode()).isEqualTo("extractor_uncertain");
    }

    // ------------------------------------------------------------------
    // 摘要 / 分数 / 覆盖率（E.4-B 核心）
    // ------------------------------------------------------------------

    @Test
    @DisplayName("摘要与明细一致：五类计数之和 = 总数，已评估 = 三类之和")
    void summaryIsConsistent() {
        MatchReport report = fullReport();
        MatchSummary summary = report.summary();

        assertThat(summary.totalRequirements()).isEqualTo(report.requirements().size());
        assertThat(summary.matchedCount() + summary.partiallyMatchedCount()
                + summary.notMatchedCount() + summary.insufficientEvidenceCount()
                + summary.conflictingEvidenceCount()).isEqualTo(summary.totalRequirements());
        assertThat(summary.evaluatedRequirements())
                .isEqualTo(summary.matchedCount() + summary.partiallyMatchedCount()
                        + summary.notMatchedCount());
        assertThat(summary.evidenceCoverage()).isEqualTo(report.coverage());
    }

    @Test
    @DisplayName("证据不足不计入分母，但计入覆盖率（0.35 权重的技能维度仍得 1.0）")
    void insufficientExcludedFromDenominatorButCountedInCoverage() {
        MatchReport report = fullReport();
        DimensionScore skills = byDimension(report, MatchDimension.SKILLS);

        // 技能维度 3 条：Java/Spring（matched）、精通 MySQL（证据只到熟悉 → partial）、
        // Kubernetes（证据不足）。证据不足不进分母，所以得分 = (1 + 0.5) / 2。
        assertThat(skills.totalCount()).isEqualTo(3);
        assertThat(skills.ratedCount()).isEqualTo(2);
        assertThat(skills.insufficient()).isEqualTo(1);
        assertThat(skills.score()).isEqualTo(0.75);
        assertThat(report.coverage()).isLessThan(1.0);
    }

    @Test
    @DisplayName("一半要求证据不足：分数只反映已评估部分，覆盖率如实下降")
    void halfInsufficient_scoreReflectsEvaluatedOnly() {
        String resume = "6 年 Java 后端开发经验";
        MatchReport report = engine.evaluate(context(
                ResumeEvidenceBundle.of(1, 11, 1, resume),
                List.of(requirement(JD, "熟悉 Java 与 Spring Boot", RequirementCategory.SKILL,
                                RequirementLevel.REQUIRED, List.of("java"), null, null, false),
                        requirement(JD, "5 年以上后端开发经验", RequirementCategory.EXPERIENCE,
                                RequirementLevel.REQUIRED, List.of(), 5, null, false),
                        requirement(JD, "了解 Kubernetes", RequirementCategory.SKILL,
                                RequirementLevel.PREFERRED, List.of("kubernetes"), null, null, false),
                        requirement(JD, "工作地点：重庆", RequirementCategory.LOCATION,
                                RequirementLevel.REQUIRED, List.of("重庆"), null, null, false))));

        assertThat(report.summary().evaluatedRequirements()).isEqualTo(2);
        assertThat(report.summary().insufficientEvidenceCount()).isEqualTo(2);
        assertThat(report.coverage()).isEqualTo(0.5);
        assertThat(report.scoreTotal()).isNotNull()
                .isBetween(java.math.BigDecimal.ZERO, MAX_SCORE);
    }

    @Test
    @DisplayName("全部证据不足：分数为 null（不得伪造 0 分或 100 分）")
    void allInsufficient_scoreIsNull() {
        MatchReport report = engine.evaluate(context(
                ResumeEvidenceBundle.of(1, 11, 1, "会写一点 Python 脚本"),
                List.of(requirement(JD, "熟悉 Java 与 Spring Boot", RequirementCategory.SKILL,
                                RequirementLevel.REQUIRED, List.of("java"), null, null, false),
                        requirement(JD, "了解 Kubernetes", RequirementCategory.SKILL,
                                RequirementLevel.PREFERRED, List.of("kubernetes"), null, null, false))));

        assertThat(report.scoreTotal()).isNull();
        assertThat(report.scoreAvailable()).isFalse();
        assertThat(report.coverage()).isZero();
        assertThat(report.summary().evaluatedRequirements()).isZero();
        assertThat(report.overallVerdict()).isEqualTo(MatchVerdict.INSUFFICIENT_EVIDENCE);
    }

    @Test
    @DisplayName("存在明确不匹配：整体 not_matched，分数仍可计算（只反映已评估部分）")
    void notMatchedStillHasScore() {
        MatchReport report = engine.evaluate(context(
                ResumeEvidenceBundle.of(1, 11, 1, "2 年后端开发经验，熟悉 Java"),
                List.of(requirement(JD, "5 年以上后端开发经验", RequirementCategory.EXPERIENCE,
                        RequirementLevel.REQUIRED, List.of(), 5, null, false))));

        assertThat(report.scoreTotal()).isNotNull();
        assertThat(report.overallVerdict()).isEqualTo(MatchVerdict.NOT_MATCHED);
        assertThat(report.summary().notMatchedCount()).isEqualTo(1);
    }

    @Test
    @DisplayName("必需要求失败才影响整体结论；加分项失败不影响")
    void onlyRequiredFailuresAffectOverallVerdict() {
        MatchReport report = fullReport();
        // 加分项 Kubernetes 证据不足，但必需要求全部有结论 → 不因加分项变成 not_matched
        assertThat(report.requirements().stream()
                .filter(item -> item.requirement().level() == RequirementLevel.PREFERRED)
                .allMatch(item -> item.verdict() == MatchVerdict.INSUFFICIENT_EVIDENCE)).isTrue();
        assertThat(report.overallVerdict()).isNotEqualTo(MatchVerdict.NOT_MATCHED);
    }

    @Test
    @DisplayName("总分在 [0,100] 内、三位小数，且同输入可复现")
    void scoreIsBoundedRoundedAndDeterministic() {
        MatchReport first = fullReport();
        MatchReport second = fullReport();
        assertThat(first.scoreTotal()).isBetween(java.math.BigDecimal.ZERO, MAX_SCORE);
        // 三位小数（与 DECIMAL(6,3) 一致）：不是 61.5，而是 61.500
        assertThat(first.scoreTotal().scale()).isEqualTo(3);
        assertThat(first.scoreTotal()).isEqualTo(second.scoreTotal());
        assertThat(first.overallVerdict()).isEqualTo(second.overallVerdict());
    }

    @Test
    @DisplayName("E.4-C1：overall verdict 可由完整明细确定性重算（不依赖任何隐藏状态）")
    void overallVerdictIsRecomputableFromDetails() {
        for (MatchReport report : List.of(fullReport(), allInsufficientReport(), notMatchedReport())) {
            MatchVerdict recomputed = OverallVerdictAggregator.aggregate(
                    report.requirements(), MatchSummary.from(report.requirements()));
            assertThat(recomputed)
                    .as("报告 %s 的整体结论应可由明细重算", report.reportVersion())
                    .isEqualTo(report.overallVerdict());
        }
    }

    @Test
    @DisplayName("E.4-C1：必需项不满足 + 必需项冲突 → overall not_matched，且冲突计数保留")
    void requiredNotMatchedAndConflict_overallIsNotMatchedWithConflictCount() {
        MatchReport report = engine.evaluate(context(
                ResumeEvidenceBundle.of(1, 11, 1, "2 年后端开发经验；不熟悉 Kubernetes；熟悉 Kubernetes"),
                List.of(requirement(CONFLICT_JD, "5 年以上后端开发经验", RequirementCategory.EXPERIENCE,
                                RequirementLevel.REQUIRED, List.of(), 5, null, false),
                        requirement(CONFLICT_JD, "熟悉 Kubernetes", RequirementCategory.SKILL,
                                RequirementLevel.REQUIRED, List.of("kubernetes"), null, null, false))));

        assertThat(report.overallVerdict()).isEqualTo(MatchVerdict.NOT_MATCHED);
        // 整体是一个词，但不能让冲突消失
        assertThat(report.summary().conflictingEvidenceCount()).isGreaterThan(0);
        assertThat(report.requirements())
                .anyMatch(item -> item.verdict() == MatchVerdict.CONFLICTING_EVIDENCE);
    }

    @Test
    @DisplayName("每条已评估判定都必须带证据（模型层强制）")
    void everyRatedMatchCarriesEvidence() {
        for (RequirementMatch match : fullReport().requirements()) {
            if (match.verdict() == MatchVerdict.MATCHED
                    || match.verdict() == MatchVerdict.PARTIALLY_MATCHED
                    || match.verdict() == MatchVerdict.CONFLICTING_EVIDENCE) {
                assertThat(match.evidence())
                        .as("requirement %s", match.requirement().requirementId())
                        .isNotEmpty();
            }
        }
    }

    @Test
    @DisplayName("单条证据最多 3 条且去重")
    void evidenceIsCappedAndDeduplicated() {
        MatchReport report = engine.evaluate(context(
                ResumeEvidenceBundle.of(1, 11, 1, "熟悉 Java\n熟悉 Java\n熟悉 Java\n熟悉 Java\n熟悉 Java"),
                List.of(requirement(JD, "熟悉 Java", RequirementCategory.SKILL,
                        RequirementLevel.REQUIRED, List.of("java"), null, null, false))));

        assertThat(report.requirements().get(0).evidence()).hasSize(3);
    }

    @Test
    @DisplayName("报告绑定版本与职位快照指纹，且证据来源标记为 resume_text")
    void reportCarriesVersionAndSnapshotIdentity() {
        MatchReport report = fullReport();
        assertThat(report.resumeVersionId()).isEqualTo(11L);
        assertThat(report.resumeVersionNo()).isEqualTo(3);
        assertThat(report.jdTextHash()).isEqualTo("a".repeat(64));
        assertThat(report.modelVersion()).isEqualTo(MatchingEngine.MODEL_VERSION);
        assertThat(report.reportVersion()).isEqualTo(MatchingEngine.REPORT_VERSION);
        assertThat(report.weightConfigVersion()).isEqualTo("mvp-1");
        assertThat(report.evidenceSource()).isEqualTo("resume_text");
    }

    @Test
    @DisplayName("整体 verdict 可由明细确定性重算（E.4-B 裁决：不允许随意挑一条）")
    void overallVerdictIsRecomputable() {
        MatchReport report = fullReport();

        assertThat(OverallVerdictAggregator.aggregate(report.requirements(), report.summary()))
                .isEqualTo(report.overallVerdict());
    }

    // ------------------------------------------------------------------
    // 夹具
    // ------------------------------------------------------------------

    private MatchReport fullReport() {
        return evaluate(List.of(
                requirement(JD, "熟悉 Java 与 Spring Boot", RequirementCategory.SKILL,
                        RequirementLevel.REQUIRED, List.of("java", "spring boot"), null, null, false),
                requirement(JD, "精通 MySQL", RequirementCategory.SKILL,
                        RequirementLevel.REQUIRED, List.of("mysql"), null, null, false),
                requirement(JD, "5 年以上后端开发经验", RequirementCategory.EXPERIENCE,
                        RequirementLevel.REQUIRED, List.of(), 5, null, false),
                requirement(JD, "本科及以上学历", RequirementCategory.EDUCATION,
                        RequirementLevel.REQUIRED, List.of(), null, "本科", false),
                requirement(JD, "工作地点：重庆", RequirementCategory.LOCATION,
                        RequirementLevel.REQUIRED, List.of("重庆"), null, null, false),
                requirement(JD, "负责高并发交易系统的设计与开发", RequirementCategory.RESPONSIBILITY,
                        RequirementLevel.UNSPECIFIED, List.of("高并发"), null, null, false),
                requirement(JD, "了解 Kubernetes", RequirementCategory.SKILL,
                        RequirementLevel.PREFERRED, List.of("kubernetes"), null, null, false)));
    }

    private MatchReport evaluate(List<JobRequirement> requirements) {
        return engine.evaluate(context(ResumeEvidenceBundle.of(1, 11, 3, RESUME), requirements));
    }

    /** 全部证据不足的报告（分数为 null）。 */
    private MatchReport allInsufficientReport() {
        return engine.evaluate(context(
                ResumeEvidenceBundle.of(1, 11, 1, "会写一点 Python 脚本"),
                List.of(requirement(JD, "熟悉 Java 与 Spring Boot", RequirementCategory.SKILL,
                        RequirementLevel.REQUIRED, List.of("java"), null, null, false))));
    }

    /** 存在明确不满足的报告。 */
    private MatchReport notMatchedReport() {
        return engine.evaluate(context(
                ResumeEvidenceBundle.of(1, 11, 1, "2 年后端开发经验，熟悉 Java"),
                List.of(requirement(JD, "5 年以上后端开发经验", RequirementCategory.EXPERIENCE,
                        RequirementLevel.REQUIRED, List.of(), 5, null, false))));
    }

    private static MatchingEngine.MatchContext context(
            ResumeEvidenceBundle evidence, List<JobRequirement> requirements) {
        return new MatchingEngine.MatchContext(
                1, 11, evidence.versionNo(), 5,
                Instant.parse("2026-11-27T00:00:00Z"), "a".repeat(64), evidence, requirements);
    }

    private static DimensionScore byDimension(MatchReport report, MatchDimension dimension) {
        return report.dimensions().stream()
                .filter(item -> item.dimension() == dimension)
                .findFirst()
                .orElseThrow();
    }

    /** 按 JD 原文定位片段，保证偏移与原文一致（否则 JobRequirement 构造即失败）。 */
    private static JobRequirement requirement(
            String jd,
            String snippet,
            RequirementCategory category,
            RequirementLevel level,
            List<String> keywords,
            Integer years,
            String education,
            boolean uncertain) {
        int start = jd.indexOf(snippet);
        if (start < 0) {
            throw new IllegalArgumentException("夹具片段不在 JD 中：" + snippet);
        }
        return new JobRequirement(
                "req-" + Math.abs(snippet.hashCode() % 1000), category, level, snippet, snippet,
                keywords, years, education, start, start + snippet.length(), uncertain);
    }
}
