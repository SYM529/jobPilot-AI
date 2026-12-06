package com.jobpilot.claim.repository;

import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.Optional;

import com.jobpilot.claim.domain.ClaimEvidence;
import com.jobpilot.claim.domain.ClaimLocator;
import com.jobpilot.claim.domain.EvidenceType;
import com.jobpilot.claim.domain.StatementSource;

/**
 * 证据仓储（对应 {@code claim_evidence} 表 / ddl-spec §3.7）。
 *
 * <p><b>不可覆盖</b>：没有 updateText。修改自述 = 新增证据 + 旧证据
 * {@link #markSuperseded}（只写 {@code superseded_by_evidence_id}，其余列原样保留）。
 * 这也是"不允许原地复活"的实现边界：{@code markSuperseded} 只接受
 * {@code superseded_by IS NULL} 的行，已被替代的行改不动。
 *
 * <p><b>隔离</b>：所有方法带 {@code userId}；跨用户读写在接口层不可达。
 */
public interface ClaimEvidenceRepository {

    /** 写入证据（{@code created_at} 由数据库时钟生成）。 */
    ClaimEvidence insert(NewEvidence evidence);

    /** 按主键 + 用户查询。 */
    Optional<ClaimEvidence> findByIdAndUserId(long id, long userId);

    /**
     * 按证据业务 ID + 用户查询（E.5-E：证据定位入口）。
     *
     * <p>匹配报告/事实详情中引用的是 {@code evidence_id}（业务 ID），
     * 定位服务据此取回证据行。隔离：不属于该用户一律 empty（对外统一 404）。
     */
    Optional<ClaimEvidence> findByEvidenceIdAndUserId(String evidenceId, long userId);

    /** 某 Claim 版本的全部证据（含已被替代的，按 id 升序；用于历史追溯）。 */
    List<ClaimEvidence> findByClaim(long userId, String claimId);

    /** 多个 Claim 版本的<b>当前</b>证据（{@code superseded_by_evidence_id IS NULL}）。 */
    List<ClaimEvidence> findCurrentByClaimIds(long userId, Collection<String> claimIds);

    /** 某简历版本的<b>当前</b>证据（匹配用）。 */
    List<ClaimEvidence> findCurrentByResumeVersion(long userId, long resumeVersionId);

    /**
     * 某类型的<b>当前</b>证据（E.5-A）。
     *
     * <p>用于事实驱动的匹配：用户陈述类证据不锚定简历版本，
     * 但属于"这个人自己确认过的事实"，应随本人参与匹配
     * （族归属与最新版本规则由服务层统一裁决，本方法只按类型取数）。
     */
    List<ClaimEvidence> findCurrentByType(long userId, EvidenceType type);

    /** 该 Claim 版本是否至少有一条当前证据（确认前的前置检查）。 */
    boolean hasCurrentEvidence(long userId, String claimId);

    /**
     * 标记证据被替代（只允许对当前有效的行操作）。
     *
     * @return 受影响行数（0 = 行不存在 / 不属于该用户 / 已被替代过）
     */
    int markSuperseded(long userId, String evidenceId, String supersededByEvidenceId);

    /**
     * 新建证据内容。
     *
     * @param resumeVersionId {@code resume_excerpt} 必填；{@code user_statement} 必须为 null
     * @param locator         {@code resume_excerpt} 必填
     * @param confirmationLogId {@code user_statement} 必填（指向 action_logs.id）
     * @param statedAt        陈述时间（可空）
     */
    record NewEvidence(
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
            String excerptHash) {
    }
}
