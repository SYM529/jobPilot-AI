package com.jobpilot.claim.domain;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.Objects;

/**
 * 事实（一条 Claim 版本，对应 {@code claims} 表 / ddl-spec §3.6）。
 *
 * <h2>三级身份（D.2.4）</h2>
 * <ul>
 *   <li>{@code claimFamilyId}：<b>逻辑事实</b>跨所有版本共享的稳定身份，永不变；</li>
 *   <li>{@code claimId}：<b>单个版本</b>的业务身份，每版本不同；</li>
 *   <li>{@code versionNo}：该 family 内的版本序号，从 1 递增。</li>
 * </ul>
 * 例：逻辑事实「熟悉 Java」→ family {@code cf_a1b2}；第 1 版 {@code c_a1b2_v1}（version_no=1），
 * 用户修改后第 2 版 {@code c_a1b2_v2}（version_no=2）——<b>family 相同、claimId 不同</b>。
 *
 * <h2>不可变语义</h2>
 * <p>「修改」不是 UPDATE 文本，而是<b>新增一行</b>（新 claimId、versionNo+1、
 * supersedesId 指向旧行 id），旧行永远保留（ddl-spec §3.6 规则、DB L257）。
 * 因此本 record 没有 setter；状态流转通过 {@link #transitionTo} 产出新实例，
 * 由仓储以"条件更新"落库。
 *
 * @param id                 主键（自增）
 * @param userId             归属用户（隔离键）
 * @param claimFamilyId      逻辑事实稳定身份（ascii ≤64）
 * @param claimId            本版本业务身份（ascii ≤64）
 * @param versionNo          family 内版本序号（≥1）
 * @param claimType          事实类型
 * @param claimText          结构化事实内容（<b>不是原文</b>，原文在 claim_evidence）
 * @param claimTextHash      claimText 的 SHA-256（64 位小写十六进制）
 * @param sourceType         来源（简历解析 / 用户提供 / AI 抽取）
 * @param verificationStatus 验证状态（只能由用户动作驱动流转）
 * @param confidence         AI 对<b>提取结果</b>的置信度（0–1，三位小数；非真实性证明；用户提供时为 null）
 * @param supersedesId       同 family 上一版的 {@code claims.id}（首版为 null）
 * @param createdAt          创建时间（UTC）
 * @param updatedAt          状态变更时间（UTC；Q-02 待决，语义为"状态变更"而非"内容变更"）
 * @param deletedAt          软删除时间（null = 未删除）
 */
public record Claim(
        long id,
        long userId,
        String claimFamilyId,
        String claimId,
        int versionNo,
        ClaimType claimType,
        String claimText,
        String claimTextHash,
        ClaimSourceType sourceType,
        ClaimVerificationStatus verificationStatus,
        BigDecimal confidence,
        Long supersedesId,
        Instant createdAt,
        Instant updatedAt,
        Instant deletedAt) {

    /** 业务 ID 的最大长度（与 {@code VARCHAR(64) ascii} 一致）。 */
    public static final int MAX_BUSINESS_ID_LENGTH = 64;

    private static final BigDecimal MAX_CONFIDENCE = new BigDecimal("1");

    public Claim {
        if (id <= 0) {
            throw new IllegalArgumentException("id 必须为正整数");
        }
        if (userId <= 0) {
            throw new IllegalArgumentException("userId 必须为正整数");
        }
        requireBusinessId(claimFamilyId, "claimFamilyId");
        requireBusinessId(claimId, "claimId");
        if (versionNo < 1) {
            throw new IllegalArgumentException("version_no 必须从 1 开始");
        }
        Objects.requireNonNull(claimType, "claimType 不能为 null");
        if (claimText == null || claimText.isBlank()) {
            throw new IllegalArgumentException("claim_text 不能为空白（事实内容必须可读）");
        }
        requireSha256(claimTextHash, "claimTextHash");
        Objects.requireNonNull(sourceType, "sourceType 不能为 null");
        Objects.requireNonNull(verificationStatus, "verificationStatus 不能为 null");
        if (confidence != null) {
            if (confidence.compareTo(BigDecimal.ZERO) < 0
                    || confidence.compareTo(MAX_CONFIDENCE) > 0) {
                throw new IllegalArgumentException("confidence 必须在 [0,1] 内或为 null");
            }
            if (confidence.stripTrailingZeros().scale() > 3) {
                throw new IllegalArgumentException("confidence 小数位不得超过 3（DECIMAL(4,3)）");
            }
        }
        if (supersedesId != null && supersedesId <= 0) {
            throw new IllegalArgumentException("supersedesId 必须为正整数或 null");
        }
        if (supersedesId != null && versionNo == 1) {
            throw new IllegalArgumentException("首版（version_no=1）不得有 supersedesId");
        }
        if (versionNo > 1 && supersedesId == null) {
            throw new IllegalArgumentException("非首版必须指向上一版（supersedesId 不能为 null）");
        }
        Objects.requireNonNull(createdAt, "createdAt 不能为 null");
        Objects.requireNonNull(updatedAt, "updatedAt 不能为 null");
    }

    /** 是否已软删除。 */
    public boolean isDeleted() {
        return deletedAt != null;
    }

    /** 是否已验证（唯一允许被匹配/生成引用的状态）。 */
    public boolean isVerified() {
        return verificationStatus.consumable() && !isDeleted();
    }

    /**
     * 状态流转（产出新实例，不修改原对象）。
     *
     * <p>只允许 {@code needs_review → verified/rejected}：其余转换直接抛异常，
     * 避免"拒绝后再确认""重复确认"这类静默覆盖。
     */
    public Claim transitionTo(ClaimVerificationStatus target, Instant at) {
        Objects.requireNonNull(target, "target 不能为 null");
        Objects.requireNonNull(at, "at 不能为 null");
        if (verificationStatus != ClaimVerificationStatus.NEEDS_REVIEW) {
            throw new IllegalStateException(
                    "只允许从 needs_review 流转，当前状态：" + verificationStatus.dbValue());
        }
        if (target == ClaimVerificationStatus.NEEDS_REVIEW) {
            throw new IllegalArgumentException("目标状态不能与当前状态相同");
        }
        return new Claim(id, userId, claimFamilyId, claimId, versionNo, claimType, claimText,
                claimTextHash, sourceType, target, confidence, supersedesId, createdAt, at, deletedAt);
    }

    private static void requireBusinessId(String value, String field) {
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException(field + " 不能为空白");
        }
        if (value.length() > MAX_BUSINESS_ID_LENGTH) {
            throw new IllegalArgumentException(field + " 长度不得超过 " + MAX_BUSINESS_ID_LENGTH);
        }
        for (int index = 0; index < value.length(); index++) {
            char ch = value.charAt(index);
            // 列是 ascii_bin：非 ASCII 字符进不去，也不能在这里静默截断
            if (ch > 0x7F) {
                throw new IllegalArgumentException(field + " 只允许 ASCII 字符");
            }
        }
    }

    private static void requireSha256(String value, String field) {
        if (value == null || !value.matches("[0-9a-f]{64}")) {
            throw new IllegalArgumentException(field + " 必须是 64 位小写十六进制");
        }
    }
}
