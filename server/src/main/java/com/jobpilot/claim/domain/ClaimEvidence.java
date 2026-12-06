package com.jobpilot.claim.domain;

import java.time.Instant;
import java.util.Objects;

/**
 * 事实证据（对应 {@code claim_evidence} 表 / ddl-spec §3.7）。
 *
 * <p><b>一条证据只属于一个 Claim 版本</b>（{@code claimId} 是版本级业务 ID），
 * 同时携带 {@code claimFamilyId} 以便证据替代链可以跨版本
 * （V1 的证据可以指向 V2 的证据，但绝不能跨 family、跨用户）。
 *
 * <p><b>类型与字段的强制关系</b>（构造器 + 数据库 CHECK 双重保证）：
 * <ul>
 *   <li>{@code resume_excerpt}：{@code resumeVersionId} 必填、{@code locator} 必填、
 *       {@code confirmationLogId} 必须为 null；</li>
 *   <li>{@code user_statement}：{@code resumeVersionId} 必须为 null、
 *       {@code confirmationLogId} 必填、{@code statementSource} 必填；</li>
 *   <li>{@code supporting_doc}：{@code docKey} 必填。</li>
 * </ul>
 *
 * <p><b>历史不可覆盖</b>：修改/撤回自述不 UPDATE 本行，而是把本行
 * {@code supersededByEvidenceId} 指向新证据，并新增一行（ddl-spec §3.7 规则）。
 * 「不允许原地复活」：已被替代的证据不得把 {@code supersededByEvidenceId} 改回 null。
 *
 * @param id                      主键
 * @param userId                  归属用户
 * @param claimId                 所属 Claim <b>版本</b>业务 ID
 * @param claimFamilyId           所属逻辑事实 ID（必须与 Claim 的 family 一致，由复合外键强制）
 * @param resumeVersionId         证据锚定的简历版本（{@code resume_excerpt} 必填）
 * @param evidenceId              证据业务 ID（ascii ≤64）
 * @param evidenceType            证据类型
 * @param evidenceText            逐字原文 / 用户陈述原文（<b>不得模型改写</b>）
 * @param locator                 原文定位四要素（{@code resume_excerpt} 必填）
 * @param statementSource         陈述来源（{@code user_statement} 必填）
 * @param statedAt                陈述时间（可空）
 * @param confirmationLogId       确认动作的审计记录 id（{@code user_statement} 必填）
 * @param docKey                  证明材料键（{@code supporting_doc} 必填）
 * @param docPage                 证明材料页码
 * @param fileSha256              证明材料文件哈希
 * @param excerptHash             evidenceText 的 SHA-256
 * @param createdAt               创建时间（UTC）
 * @param supersededByEvidenceId  替代它的新证据 ID（null = 当前有效）
 */
public record ClaimEvidence(
        long id,
        long userId,
        String claimId,
        String claimFamilyId,
        Long resumeVersionId,
        String evidenceId,
        EvidenceType evidenceType,
        String evidenceText,
        ClaimLocator locator,
        StatementSource statementSource,
        Instant statedAt,
        Long confirmationLogId,
        String docKey,
        Integer docPage,
        String fileSha256,
        String excerptHash,
        Instant createdAt,
        String supersededByEvidenceId) {

    public ClaimEvidence {
        if (id <= 0) {
            throw new IllegalArgumentException("id 必须为正整数");
        }
        if (userId <= 0) {
            throw new IllegalArgumentException("userId 必须为正整数");
        }
        requireBusinessId(claimId, "claimId");
        requireBusinessId(claimFamilyId, "claimFamilyId");
        requireBusinessId(evidenceId, "evidenceId");
        Objects.requireNonNull(evidenceType, "evidenceType 不能为 null");
        if (evidenceText == null || evidenceText.isBlank()) {
            throw new IllegalArgumentException("evidence_text 不能为空白（证据必须是可核对的文本）");
        }
        if (supersededByEvidenceId != null && supersededByEvidenceId.equals(evidenceId)) {
            throw new IllegalArgumentException("证据不得把自己标记为已被替代（自指）");
        }
        requireSha256IfPresent(fileSha256, "fileSha256");
        requireSha256IfPresent(excerptHash, "excerptHash");
        Objects.requireNonNull(createdAt, "createdAt 不能为 null");

        switch (evidenceType) {
            case RESUME_EXCERPT -> {
                if (resumeVersionId == null) {
                    throw new IllegalArgumentException("简历摘录证据必须绑定 resumeVersionId");
                }
                if (locator == null) {
                    throw new IllegalArgumentException("简历摘录证据必须有 locator（页码/段落/字符区间）");
                }
                if (confirmationLogId != null) {
                    throw new IllegalArgumentException(
                            "简历摘录证据的 confirmationLogId 必须为 null（可信度来自原文，不来自确认动作）");
                }
                if (!locator.matchesLengthOf(evidenceText)) {
                    throw new IllegalArgumentException(
                            "locator 区间长度与证据文本不一致（证据必须是逐字片段）");
                }
            }
            case USER_STATEMENT -> {
                if (resumeVersionId != null) {
                    throw new IllegalArgumentException("用户陈述证据不得绑定简历版本");
                }
                if (confirmationLogId == null) {
                    throw new IllegalArgumentException(
                            "用户陈述证据必须有确认记录（未确认的自述只能停留在 needs_review）");
                }
                if (statementSource == null) {
                    throw new IllegalArgumentException("用户陈述证据必须声明 statement_source");
                }
            }
            case SUPPORTING_DOC -> {
                if (docKey == null || docKey.isBlank()) {
                    throw new IllegalArgumentException("证明材料证据必须有 doc_key");
                }
            }
        }
    }

    /** 是否已被替代（被替代的证据不得再被引用为新事实的支撑）。 */
    public boolean isSuperseded() {
        return supersededByEvidenceId != null;
    }

    /** 是否仍是当前有效证据（匹配/生成只允许引用当前证据）。 */
    public boolean isCurrent() {
        return supersededByEvidenceId == null;
    }

    private static void requireBusinessId(String value, String field) {
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException(field + " 不能为空白");
        }
        if (value.length() > Claim.MAX_BUSINESS_ID_LENGTH) {
            throw new IllegalArgumentException(field + " 长度不得超过 " + Claim.MAX_BUSINESS_ID_LENGTH);
        }
        for (int index = 0; index < value.length(); index++) {
            if (value.charAt(index) > 0x7F) {
                throw new IllegalArgumentException(field + " 只允许 ASCII 字符");
            }
        }
    }

    private static void requireSha256IfPresent(String value, String field) {
        if (value != null && !value.matches("[0-9a-f]{64}")) {
            throw new IllegalArgumentException(field + " 必须是 64 位小写十六进制");
        }
    }
}
