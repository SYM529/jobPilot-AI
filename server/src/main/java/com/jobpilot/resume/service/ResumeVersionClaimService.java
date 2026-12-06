package com.jobpilot.resume.service;

import java.util.List;
import java.util.Objects;

import com.jobpilot.claim.service.ClaimService;
import com.jobpilot.resume.domain.ResumeVersion;

/**
 * 简历版本 → 事实/证据的只读关联服务（E.12 / E12-5）。
 *
 * <p><b>只做两件事</b>：
 * <ol>
 *   <li><b>归属校验</b>：先用 {@link ResumeService#requireVersion} 以
 *       (versionId, resumeId, userId) 三元组确认"这个版本确实属于这份简历、这份简历确实属于你"，
 *       否则 404 {@code 40404}（不区分"不存在"与"不属于你"）；</li>
 *   <li>把校验通过的版本 id 交给 {@link ClaimService#claimsForResumeVersion} 取事实与证据。</li>
 * </ol>
 *
 * <p><b>为什么不自己查证据</b>：证据的准入/替代链/身份待定判定都属于事实层
 * （E.9 已验收规则），在简历模块重写一遍就等于制造第二套判定标准。
 * 这里刻意只做"校验 + 转调"。
 *
 * <p><b>为什么不信任 {@code resumeId} 与 {@code versionId} 的组合</b>：
 * 只传 {@code versionId} 就能读到别人的证据（版本表虽有 userId 列，
 * 但漏写条件就是数据泄露）。所有路径都必须经过三元组校验。
 */
public class ResumeVersionClaimService {

    private final ResumeService resumeService;

    private final ClaimService claimService;

    public ResumeVersionClaimService(ResumeService resumeService, ClaimService claimService) {
        this.resumeService = Objects.requireNonNull(resumeService, "resumeService 不能为 null");
        this.claimService = Objects.requireNonNull(claimService, "claimService 不能为 null");
    }

    /**
     * 某版本当前支撑的事实（含该版本证据）。
     *
     * @throws com.jobpilot.common.exception.BusinessException
     *         404 40403 简历不存在/不属于当前用户；404 40404 版本不存在/不属于该简历
     */
    public List<ClaimService.AnchoredClaim> claimsForVersion(
            long userId, long resumeId, long versionId) {
        ResumeVersion version = resumeService.requireVersion(userId, resumeId, versionId);
        return claimService.claimsForResumeVersion(userId, version.id());
    }
}
