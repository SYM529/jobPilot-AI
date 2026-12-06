package com.jobpilot.claim.service;

import java.util.Objects;
import java.util.Optional;

import com.jobpilot.claim.domain.Claim;
import com.jobpilot.claim.domain.ClaimEvidence;
import com.jobpilot.claim.domain.EvidenceType;
import com.jobpilot.claim.repository.ClaimEvidenceRepository;
import com.jobpilot.common.api.ApiErrorCode;
import com.jobpilot.common.exception.BusinessException;
import com.jobpilot.resume.domain.Resume;
import com.jobpilot.resume.domain.ResumeVersion;
import com.jobpilot.resume.repository.ResumeRepository;
import com.jobpilot.resume.repository.ResumeVersionRepository;

/**
 * 证据定位服务（E.5-E）：从证据业务 ID 定位到原文。
 *
 * <h2>定位原则</h2>
 * <ul>
 *   <li><b>只用真实保存的数据</b>：{@code resume_version_id}、{@code charStart/charEnd}
 *       来自证据行本身；<b>不做相似文本搜索猜测定位</b>；</li>
 *   <li><b>历史快照优先</b>：{@code evidenceText} 取自证据行（历史证据不被当前
 *       Claim 内容替换——修改产生新版本，旧证据行原样保留）；</li>
 *   <li><b>失效如实报告</b>：版本不存在 → {@code version_not_found}；偏移越界 →
 *       {@code offset_out_of_range}；内容与证据不再逐字一致 → {@code content_changed}。
 *       绝不伪造缺失字段、不破坏旧快照；</li>
 *   <li><b>用户陈述不伪造简历锚点</b>：{@code user_statement} 证据没有简历定位
 *       （{@code resumeAnchor = null}，原因 {@code user_statement}），改为返回
 *       Claim 追溯信息（claimId、版本、确认状态、陈述原文）；</li>
 *   <li><b>隔离</b>：跨用户证据统一 404（40407），无法探测他人数据。</li>
 * </ul>
 *
 * <p>上下文窗口：定位成功时返回摘录前后各 {@value #CONTEXT_RADIUS} 字符的上下文
 * 与摘录在上下文中的相对偏移——前端据此高亮，不需要拉取整份简历。
 */
public class EvidenceLocationService {

    /** 上下文半径（摘录前后各取多少字符）。 */
    public static final int CONTEXT_RADIUS = 160;

    private final ClaimEvidenceRepository evidence;

    private final ClaimService claimService;

    private final ResumeVersionRepository versions;

    private final ResumeRepository resumes;

    public EvidenceLocationService(
            ClaimEvidenceRepository evidence,
            ClaimService claimService,
            ResumeVersionRepository versions,
            ResumeRepository resumes) {
        this.evidence = Objects.requireNonNull(evidence, "evidence 不能为 null");
        this.claimService = Objects.requireNonNull(claimService, "claimService 不能为 null");
        this.versions = Objects.requireNonNull(versions, "versions 不能为 null");
        this.resumes = Objects.requireNonNull(resumes, "resumes 不能为 null");
    }

    /**
     * 定位证据。
     *
     * @throws BusinessException 404 40407 证据不存在或不属于当前用户
     */
    public Location locate(long userId, String evidenceId) {
        ClaimEvidence row = evidence.findByEvidenceIdAndUserId(evidenceId, userId)
                .orElseThrow(() -> new BusinessException(ApiErrorCode.CLAIM_NOT_FOUND, null));

        Claim claim = claimService.find(userId, row.claimId()).orElse(null);
        String verificationStatus = claim == null ? null : claim.verificationStatus().dbValue();
        String statementSource = row.statementSource() == null
                ? null : row.statementSource().dbValue();

        if (row.evidenceType() == EvidenceType.USER_STATEMENT) {
            // 用户陈述：没有简历原文锚点（不伪造），追溯信息走 Claim
            return new Location(
                    row.evidenceId(), row.evidenceType().dbValue(), row.evidenceText(),
                    row.claimId(), row.claimFamilyId(), verificationStatus,
                    statementSource,
                    null, null, null, null, null,
                    false, "user_statement",
                    null, 0, 0, null);
        }

        // 简历摘录：定位三段校验——版本存在 → 偏移在界 → 逐字一致
        Long resumeVersionId = row.resumeVersionId();
        Optional<ResumeVersion> version = resumeVersionId == null
                ? Optional.empty()
                : versions.findByIdAndUser(resumeVersionId, userId);
        if (version.isEmpty()) {
            return new Location(
                    row.evidenceId(), row.evidenceType().dbValue(), row.evidenceText(),
                    row.claimId(), row.claimFamilyId(), verificationStatus,
                    statementSource,
                    resumeVersionId, null, null, null,
                    row.locator() == null ? null : new LocatorView(
                            row.locator().page(), row.locator().paragraph(),
                            row.locator().charStart(), row.locator().charEnd()),
                    false, "version_not_found",
                    null, 0, 0, null);
        }
        ResumeVersion v = version.get();
        String resumeTitle = resumes.findByIdAndUserId(v.resumeId(), userId)
                .map(Resume::title).orElse(null);

        String content = v.content();
        int charStart = row.locator() == null ? -1 : row.locator().charStart();
        int charEnd = row.locator() == null ? -1 : row.locator().charEnd();
        if (row.locator() == null || charStart < 0 || charEnd > content.length()
                || charEnd <= charStart) {
            return new Location(
                    row.evidenceId(), row.evidenceType().dbValue(), row.evidenceText(),
                    row.claimId(), row.claimFamilyId(), verificationStatus,
                    statementSource,
                    resumeVersionId, v.resumeId(), resumeTitle, v.versionNo(),
                    row.locator() == null ? null : new LocatorView(
                            row.locator().page(), row.locator().paragraph(),
                            row.locator().charStart(), row.locator().charEnd()),
                    false, "offset_out_of_range",
                    null, 0, 0, content.length());
        }
        if (!content.substring(charStart, charEnd).equals(row.evidenceText())) {
            // 内容与证据不再逐字一致（理论不可达：版本不可变；防御性如实报告）
            return new Location(
                    row.evidenceId(), row.evidenceType().dbValue(), row.evidenceText(),
                    row.claimId(), row.claimFamilyId(), verificationStatus,
                    statementSource,
                    resumeVersionId, v.resumeId(), resumeTitle, v.versionNo(),
                    new LocatorView(row.locator().page(), row.locator().paragraph(),
                            charStart, charEnd),
                    false, "content_changed",
                    null, 0, 0, content.length());
        }

        int contextStart = Math.max(0, charStart - CONTEXT_RADIUS);
        int contextEnd = Math.min(content.length(), charEnd + CONTEXT_RADIUS);
        String contextText = content.substring(contextStart, contextEnd);
        return new Location(
                row.evidenceId(), row.evidenceType().dbValue(), row.evidenceText(),
                row.claimId(), row.claimFamilyId(), verificationStatus,
                statementSource,
                resumeVersionId, v.resumeId(), resumeTitle, v.versionNo(),
                new LocatorView(row.locator().page(), row.locator().paragraph(),
                        charStart, charEnd),
                true, null,
                contextText, charStart - contextStart, charEnd - contextStart,
                content.length());
    }

    /** 定位结果。 */
    public record Location(
            String evidenceId,
            String evidenceType,
            String evidenceText,
            String claimId,
            String claimFamilyId,
            String verificationStatus,
            String statementSource,
            Long resumeVersionId,
            Long resumeId,
            String resumeTitle,
            Integer versionNo,
            LocatorView locator,
            boolean locatable,
            String failureReason,
            String contextText,
            int excerptStartInContext,
            int excerptEndInContext,
            Integer contentLength) {
    }

    /**
     * 定位四要素视图（与 claim locator JSON 键一致）。{@code paragraph} 为 1-based 且可为
     * {@code null}（E.9-R1 / R2）：null 表示无法确定段落，绝不下发为 0。
     */
    public record LocatorView(Integer page, Integer paragraph, int charStart, int charEnd) {
    }
}
