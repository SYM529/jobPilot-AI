package com.jobpilot.application.domain;

import java.time.Instant;
import java.util.Objects;

/**
 * 生成材料的事实引用快照（对应 {@code generation_claim_refs} 表 / ddl-spec §3.7b 的**语义子集**）。
 *
 * <p><b>持久化</b>：{@code app.persistence.mode=jdbc} 时落 {@code generation_claim_refs}
 * （V17，{@code JdbcGenerationClaimRefRepository}）；{@code memory} 模式由内存 Store 承载。
 * 本 record 字段与表列一一对应。
 *
 * <p><b>追溯语义（E.6-A 硬约束）</b>：
 * <ul>
 *   <li>{@code claimId} 是 <b>Claim 版本级业务 ID</b>（记录引用那一刻的版本）——
 *       绝不保存 family ID 后动态读取最新内容冒充历史引用；</li>
 *   <li>引用在版本保存时一次性定格，后续 Claim 修改不影响本记录；</li>
 *   <li>{@code evidenceId} 可空（陈述类证据无锚点；可空性由 FK 语义保证）；</li>
 *   <li>{@code claimRole}：ENUM('primary','supporting') 两值不得增删。</li>
 * </ul>
 */
public record GenerationClaimRef(
        long id,
        long userId,
        long applicationVersionId,
        int bulletIndex,
        String claimId,
        String evidenceId,
        GenerationClaimRefRole role,
        Instant createdAt) {

    public GenerationClaimRef {
        if (id <= 0) {
            throw new IllegalArgumentException("id 必须为正整数");
        }
        if (userId <= 0 || applicationVersionId <= 0) {
            throw new IllegalArgumentException("userId / applicationVersionId 必须为正整数");
        }
        if (bulletIndex < 0) {
            throw new IllegalArgumentException("bulletIndex 不能为负");
        }
        requireBusinessId(claimId, "claimId");
        if (evidenceId != null) {
            requireBusinessId(evidenceId, "evidenceId");
        }
        Objects.requireNonNull(role, "role 不能为 null");
        Objects.requireNonNull(createdAt, "createdAt 不能为 null");
    }

    private static void requireBusinessId(String value, String field) {
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException(field + " 不能为空白");
        }
        if (value.length() > 64) {
            throw new IllegalArgumentException(field + " 长度不得超过 64");
        }
        for (int index = 0; index < value.length(); index++) {
            if (value.charAt(index) > 0x7F) {
                throw new IllegalArgumentException(field + " 只允许 ASCII 字符");
            }
        }
    }
}
