package com.jobpilot.match.fact;

/**
 * 简历证据来源（E.4-A 端口）。
 *
 * <p><b>为什么是端口</b>：证据的来源在冻结设计里有两个层次——
 * Claim/Evidence 表族（结构化事实 + 逐字证据）与简历版本原文。
 * Claim 表族**当前既无迁移也无代码**（见未实现边界报告），
 * 所以本版本由 {@link TextResumeEvidenceSource} 从简历版本原文提供证据；
 * 将来 Claim 落地时新增一个实现即可，匹配引擎与上层不感知差异。
 *
 * <p><b>隔离</b>：实现必须校验"简历属于该用户"且"版本属于该简历"，
 * 任一不成立就抛 {@link EvidenceSourceException}，绝不返回他人数据或空结果。
 */
public interface ResumeEvidenceSource {

    /**
     * 加载证据包。
     *
     * @param userId          当前用户（只来自认证上下文）
     * @param resumeId        简历
     * @param resumeVersionId 简历版本
     * @return 逐行证据包
     * @throws EvidenceSourceException 简历/版本不存在或不属于该用户
     */
    ResumeEvidenceBundle load(long userId, long resumeId, long resumeVersionId);
}
