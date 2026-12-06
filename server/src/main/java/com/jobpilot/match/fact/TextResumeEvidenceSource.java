package com.jobpilot.match.fact;

import com.jobpilot.resume.domain.Resume;
import com.jobpilot.resume.domain.ResumeVersion;
import com.jobpilot.resume.repository.ResumeRepository;
import com.jobpilot.resume.repository.ResumeVersionRepository;

/**
 * 从简历版本原文提供证据（E.4-A 默认实现）。
 *
 * <p>数据来源是**已落库的真实表**：{@code resumes} 与 {@code resume_versions}
 * （E.3-A / V4、V5 迁移）。因此本实现不依赖任何未落地的表结构。
 *
 * <p><b>三重归属校验</b>（任一失败都抛异常，不返回空证据）：
 * <ol>
 *   <li>简历属于该用户（{@code userId} 来自认证上下文，不来自请求体）；</li>
 *   <li>版本属于该简历（{@code findByIdAndResumeAndUser} 的三元组条件）；</li>
 *   <li>版本正文非空白（解析失败/空文本的版本不能拿来匹配）。</li>
 * </ol>
 *
 * <p>注意：本实现只**读取**简历，不修改简历、不写 Claim、不触发任何重解析。
 */
public class TextResumeEvidenceSource implements ResumeEvidenceSource {

    private final ResumeRepository resumes;

    private final ResumeVersionRepository versions;

    public TextResumeEvidenceSource(ResumeRepository resumes, ResumeVersionRepository versions) {
        this.resumes = resumes;
        this.versions = versions;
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

        String content = version.content();
        if (content == null || content.isBlank()) {
            throw new EvidenceSourceException(
                    "resume_version_empty", "该简历版本没有可匹配的文本（解析可能失败）");
        }
        return ResumeEvidenceBundle.of(resumeId, resumeVersionId, version.versionNo(), content);
    }
}
