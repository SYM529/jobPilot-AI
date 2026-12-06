package com.jobpilot.match.domain;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.Objects;

/**
 * 匹配结果行（E.4-A，对应 {@code job_matches} 表 / ddl-spec §3.11）。
 *
 * <p>字段与 DDL 一一对应：{@code id, user_id, job_id, resume_version_id, score_total,
 * dim_scores, verdict, reasons, gaps, hard_gates, model_version, weight_config_version,
 * created_at}。
 *
 * <p><b>JSON 列以原文保存</b>：{@code dim_scores/reasons/gaps/hard_gates} 在领域对象里是
 * JSON 文本，而不是解析后的对象——这样写库与读库是**同一份字节**，
 * 不会因为二次序列化把报告改形；解析与呈现交给 {@code MatchReportCodec}。
 *
 * <p><b>没有 updated_at</b>：DDL 中没有该列（匹配结果不可变，唯一键包含算法与权重版本），
 * 因此这里也不虚构"更新时间"。
 *
 * <p><b>E.4-B 裁决</b>：{@code score_total} 允许 NULL（Q-15），
 * {@code resume_id} 必须与本行一起写入，用于"版本属于该简历"的复合外键（FK-1）。
 *
 * @param id                 主键
 * @param userId             归属用户（隔离键）
 * @param jobId              职位
 * @param resumeId           简历（FK-1：与 resume_version_id 一起锁定归属）
 * @param resumeVersionId    简历版本（只绑版本，不绑简历 id——简历更新后旧报告仍指向旧版本）
 * @param scoreTotal         总分（0-100，最多三位小数）；<b>null = 没有可评估要求，无法计算</b>。
 *                           使用 {@link BigDecimal} 而非 {@code double}：列类型是
 *                           {@code DECIMAL(6,3)}，二进制浮点会在 0.1 这类值上引入误差，
 *                           也会让"写出 61.500、读回 61.5"看起来像数据变了。
 * @param verdict            整体判定（Q-16 五值）
 * @param dimScoresJson      维度分明细 JSON
 * @param reasonsJson        报告解释包 JSON（含逐条要求结果与建议）
 * @param gapsJson           缺口清单 JSON
 * @param hardGatesJson      未满足的必需条件 JSON
 * @param modelVersion       算法版本
 * @param weightConfigVersion 权重配置版本
 * @param createdAt          创建时间（数据库时钟，UTC）
 */
public record JobMatch(
        long id,
        long userId,
        long jobId,
        long resumeId,
        long resumeVersionId,
        BigDecimal scoreTotal,
        MatchVerdict verdict,
        String dimScoresJson,
        String reasonsJson,
        String gapsJson,
        String hardGatesJson,
        String modelVersion,
        String weightConfigVersion,
        Instant createdAt) {

    /** 分数上限（与列 {@code DECIMAL(6,3)} 的业务语义一致）。 */
    private static final BigDecimal MAX_SCORE = new BigDecimal("100");

    /** 允许的最大小数位。 */
    private static final int SCALE = 3;

    public JobMatch {
        if (id <= 0) {
            throw new IllegalArgumentException("id 必须为正整数");
        }
        if (userId <= 0) {
            throw new IllegalArgumentException("userId 必须为正整数");
        }
        if (jobId <= 0) {
            throw new IllegalArgumentException("jobId 必须为正整数");
        }
        if (resumeId <= 0) {
            throw new IllegalArgumentException("resumeId 必须为正整数");
        }
        if (resumeVersionId <= 0) {
            throw new IllegalArgumentException("resumeVersionId 必须为正整数");
        }
        if (scoreTotal != null) {
            // 与 DECIMAL(6,3) 对齐：范围 [0,100]，小数位不超过 3。
            // 用 compareTo 而不是 equals：BigDecimal.equals 会比较 scale，
            // 100 与 100.000 在业务上是同一个分数。
            if (scoreTotal.compareTo(BigDecimal.ZERO) < 0
                    || scoreTotal.compareTo(MAX_SCORE) > 0) {
                throw new IllegalArgumentException("scoreTotal 必须在 [0,100] 内或为 null");
            }
            if (scoreTotal.stripTrailingZeros().scale() > SCALE) {
                throw new IllegalArgumentException("scoreTotal 小数位不得超过 3（列类型 DECIMAL(6,3)）");
            }
        }
        Objects.requireNonNull(verdict, "verdict 不能为 null");
        Objects.requireNonNull(dimScoresJson, "dim_scores 不能为 null");
        Objects.requireNonNull(reasonsJson, "reasons 不能为 null");
        Objects.requireNonNull(gapsJson, "gaps 不能为 null");
        Objects.requireNonNull(hardGatesJson, "hard_gates 不能为 null");
        Objects.requireNonNull(modelVersion, "model_version 不能为 null");
        Objects.requireNonNull(weightConfigVersion, "weight_config_version 不能为 null");
        Objects.requireNonNull(createdAt, "created_at 不能为 null");
    }
}
