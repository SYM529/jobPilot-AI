package com.jobpilot.match.fact;

import java.util.ArrayList;
import java.util.List;

import org.springframework.dao.DataAccessException;

import com.jobpilot.claim.domain.Claim;
import com.jobpilot.claim.domain.ClaimEvidence;
import com.jobpilot.claim.domain.ClaimLocator;
import com.jobpilot.claim.domain.EvidenceType;
import com.jobpilot.claim.service.ClaimService;
import com.jobpilot.match.domain.EvidenceExcerpt;
import com.jobpilot.resume.domain.Resume;
import com.jobpilot.resume.domain.ResumeVersion;
import com.jobpilot.resume.repository.ResumeRepository;
import com.jobpilot.resume.repository.ResumeVersionRepository;

/**
 * 从 <b>Claim / Evidence 事实层</b>提供匹配证据（E.4-D）。
 *
 * <p>与 {@link TextResumeEvidenceSource} 的区别不是"数据从哪读"，而是
 * <b>可引用性</b>：本实现只使用
 * 「用户已确认（verified）+ 未删除 + family 非身份待定 + 同族最新版本」的 Claim，
 * 以及锚定在该简历版本上、未被替代的证据片段。因此报告里的每条证据都能回答
 * "它来自哪条事实（claim_family_id / claim_id / version_no）、哪条证据行、
 * 哪一段原文（locator）"。
 *
 * <h2>三重校验（任一失败即拒绝，不降级）</h2>
 * <ol>
 *   <li>简历属于该用户、版本属于该简历（与文本证据源同一条三元组校验）；</li>
 *   <li>证据类型必须是 {@code resume_excerpt}（其它类型不该绑定 resume_version_id，
 *       出现即数据错误）；</li>
 *   <li><b>逐字一致</b>：{@code content.substring(charStart, charEnd)} 必须与
 *       {@code evidence_text} 完全相同。不一致说明证据与原文已经脱节，
 *       此时继续用于匹配等于引用一份不存在的原文——直接抛异常，不静默跳过。</li>
 * </ol>
 *
 * <p><b>没有已确认事实时返回空证据包</b>（而不是抛错）：匹配结论会因此变成
 * "全部证据不足"，这是对"还没确认任何事实"的诚实表达，也避免用户为了看一眼
 * 匹配而被错误拦住。
 */
public class ClaimBackedEvidenceSource implements ResumeEvidenceSource {

    private final ResumeRepository resumes;

    private final ResumeVersionRepository versions;

    private final ClaimService claimService;

    public ClaimBackedEvidenceSource(
            ResumeRepository resumes, ResumeVersionRepository versions, ClaimService claimService) {
        this.resumes = resumes;
        this.versions = versions;
        this.claimService = claimService;
    }

    @Override
    public ResumeEvidenceBundle load(long userId, long resumeId, long resumeVersionId) {
        Resume resume = resumes.findByIdAndUserId(resumeId, userId)
                .orElseThrow(() -> new EvidenceSourceException(
                        "resume_not_found", "简历不存在或不属于当前用户"));

        ResumeVersion version = versions
                .findByIdAndResumeAndUser(resumeVersionId, resumeId, userId)
                .orElseThrow(() -> new EvidenceSourceException(
                        "resume_version_not_found", "简历版本不存在或不属于该简历"));

        String content = version.content() == null ? "" : version.content();
        List<ClaimService.AdmittedFact> facts;
        try {
            facts = claimService.factsForResumeVersion(userId, resumeVersionId);
        } catch (EvidenceSourceException ex) {
            throw ex;
        } catch (DataAccessException ex) {
            // E.10-A-EXCEPTION-CLASSIFICATION-FIX：只把 **Spring 翻译过的数据库故障**判为
            // "依赖不可用"（503，可重试）——绝不能让一次数据库抖动伪装成
            // "这个人没有已确认事实"。
            //
            // 其余 RuntimeException（IllegalArgumentException / NullPointerException 等
            // 程序缺陷，以及 BusinessException 等业务异常）不在此捕获、原样传播：
            // 程序缺陷走 GlobalExceptionHandler 兜底 → 500 + 完整堆栈日志；
            // 业务异常保留自身错误码。宽泛的 catch(RuntimeException) 会把
            // "代码写错了"报成"服务暂时不可用"，并吞掉未来的业务错误码。
            throw new EvidenceSourceException(
                    "facts_query_failed", "读取事实库失败，暂时无法判断可用事实", ex);
        }

        List<EvidenceExcerpt> excerpts = new ArrayList<>();
        for (ClaimService.AdmittedFact fact : facts) {
            Claim claim = fact.claim();
            for (ClaimEvidence row : fact.evidence()) {
                excerpts.add(toExcerpt(claim, row, content));
            }
        }
        return new ResumeEvidenceBundle(
                resume.id(), version.id(), version.versionNo(), content, excerpts,
                ResumeEvidenceBundle.SOURCE_CLAIMS);
    }

    private static EvidenceExcerpt toExcerpt(Claim claim, ClaimEvidence row, String content) {
        String claimSourceType = claim.sourceType() == null ? null : claim.sourceType().dbValue();
        // 用户陈述：不在简历正文里，锚点为 null（可追溯性来自 claim / evidence 业务 ID）
        if (row.evidenceType() == EvidenceType.USER_STATEMENT) {
            return EvidenceExcerpt.ofClaimStatement(
                    row.evidenceText(), claim.claimId(), claim.claimFamilyId(),
                    row.evidenceId(), claim.verificationStatus().dbValue(),
                    claim.versionNo(), claimSourceType);
        }
        if (row.evidenceType() != EvidenceType.RESUME_EXCERPT) {
            throw new EvidenceSourceException(
                    "evidence_type_mismatch",
                    "绑定简历版本的证据必须是 resume_excerpt，实际为 "
                            + row.evidenceType().dbValue());
        }
        ClaimLocator locator = row.locator();
        if (locator == null) {
            throw new EvidenceSourceException("evidence_locator_missing", "证据缺少 locator");
        }
        int start = locator.charStart();
        int end = locator.charEnd();
        if (end > content.length()) {
            throw new EvidenceSourceException("evidence_offset_out_of_range",
                    "证据区间超出简历版本正文长度");
        }
        String slice = content.substring(start, end);
        if (!slice.equals(row.evidenceText())) {
            // 证据与原文已经脱节：宁可整份匹配失败，也不要引用一段"看起来存在"的原文
            throw new EvidenceSourceException("evidence_offset_mismatch",
                    "证据文本与简历原文该区间不一致（证据可能来自旧版简历）");
        }
        return new EvidenceExcerpt(
                EvidenceExcerpt.Origin.CLAIM_EVIDENCE,
                row.evidenceText(),
                start,
                end,
                claim.claimId(),
                claim.claimFamilyId(),
                row.evidenceId(),
                claim.verificationStatus().dbValue(),
                claim.versionNo(),
                claimSourceType);
    }
}
