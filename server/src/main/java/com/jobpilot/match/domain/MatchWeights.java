package com.jobpilot.match.domain;

import java.util.EnumMap;
import java.util.Map;

/**
 * 维度权重（E.4-A）。
 *
 * <p><b>重要：这不是已批准的业务规则。</b> 冻结设计（DB §2.11 / ddl-spec §3.11）只规定
 * {@code job_matches} 存 {@code score_total/dim_scores/weight_config_version}，
 * **没有给出任何权重**。本类提供的是 MVP 暂定默认值，目的有二：
 *
 * <ol>
 *   <li>权重集中管理（不在算法各处散落魔数）；</li>
 *   <li>通过 {@link #version()} 写入 {@code weight_config_version}，
 *       将来换权重时旧结果不被覆盖（唯一键含该列）。</li>
 * </ol>
 *
 * <p>默认权重之和必须为 1（构造时校验）。任何调整都必须同时升级 {@code version}，
 * 否则会出现"同版本不同算法"的不可复现结果。
 *
 * @param skills         技能
 * @param experience     经验年限
 * @param education      学历
 * @param location       地点
 * @param responsibility 职责与其他条件
 * @param evidenceQuality 证据覆盖
 * @param version        权重配置版本（写入 weight_config_version）
 */
public record MatchWeights(
        double skills,
        double experience,
        double education,
        double location,
        double responsibility,
        double evidenceQuality,
        String version) {

    /** 权重之和允许的误差（浮点加法）。 */
    private static final double EPSILON = 1e-9;

    public MatchWeights {
        if (version == null || version.isBlank()) {
            throw new IllegalArgumentException("权重版本不能为空");
        }
        double[] values = {skills, experience, education, location, responsibility, evidenceQuality};
        for (double value : values) {
            if (value < 0 || value > 1) {
                throw new IllegalArgumentException("单个权重必须在 [0,1] 内：" + value);
            }
        }
        double sum = skills + experience + education + location + responsibility + evidenceQuality;
        if (Math.abs(sum - 1.0) > EPSILON) {
            throw new IllegalArgumentException("权重之和必须为 1，实际为 " + sum);
        }
    }

    /**
     * MVP 暂定默认权重。
     *
     * <p>取值理由（仅供评审参考，**不是**已验证的最优配置）：技能是招聘筛选的首要维度，
     * 经验次之；学历与地点在多数 JD 中是硬门槛但不总是出现；职责覆盖用于区分
     * "关键词撞上"与"真的做过"；证据质量反映报告可信度。
     */
    public static MatchWeights mvpDefault() {
        return new MatchWeights(0.35, 0.20, 0.15, 0.10, 0.10, 0.10, "mvp-1");
    }

    /** 维度 → 权重。 */
    public double weightOf(MatchDimension dimension) {
        return switch (dimension) {
            case SKILLS -> skills;
            case EXPERIENCE -> experience;
            case EDUCATION -> education;
            case LOCATION -> location;
            case RESPONSIBILITY -> responsibility;
            case EVIDENCE_QUALITY -> evidenceQuality;
        };
    }

    /** 维度 → 权重映射（只读副本，便于报告输出）。 */
    public Map<MatchDimension, Double> asMap() {
        Map<MatchDimension, Double> map = new EnumMap<>(MatchDimension.class);
        for (MatchDimension dimension : MatchDimension.values()) {
            map.put(dimension, weightOf(dimension));
        }
        return Map.copyOf(map);
    }
}
