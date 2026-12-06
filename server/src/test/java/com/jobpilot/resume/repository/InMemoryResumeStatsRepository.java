package com.jobpilot.resume.repository;

import java.time.Instant;
import java.util.Collection;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

import com.jobpilot.claim.domain.ClaimEvidence;
import com.jobpilot.claim.repository.InMemoryClaimEvidenceRepository;
import com.jobpilot.resume.domain.ResumeVersion;

/**
 * {@link ResumeStatsRepository} 的<b>测试替身</b>（E.12）。
 *
 * <p>直接从内存仓储的真实数据算出统计，<b>不硬编码返回值</b>——
 * 否则"页面上显示 3 个版本"这种断言就变成了断言常量，测不出任何东西。
 *
 * <p>与 JDBC 实现的差异（必须说明）：这里按 id 逐个查询（测试数据量极小），
 * 真实实现是两条 GROUP BY 批量语句。统计<b>口径</b>保持一致：
 * <ul>
 *   <li>版本数 = 该简历全部版本行数；最近版本 = 最大 version_no 与其 created_at；</li>
 *   <li>证据数 = 当前有效（未被替代）证据行数；事实数 = 这些证据的不同 claimId 数。</li>
 * </ul>
 */
public class InMemoryResumeStatsRepository implements ResumeStatsRepository {

    private final InMemoryResumeVersionRepository versions;

    private final InMemoryClaimEvidenceRepository evidence;

    public InMemoryResumeStatsRepository(
            InMemoryResumeVersionRepository versions,
            InMemoryClaimEvidenceRepository evidence) {
        this.versions = Objects.requireNonNull(versions, "versions 不能为 null");
        this.evidence = Objects.requireNonNull(evidence, "evidence 不能为 null");
    }

    @Override
    public Map<Long, VersionStats> versionStatsByResume(long userId, Collection<Long> resumeIds) {
        Map<Long, VersionStats> stats = new HashMap<>();
        if (resumeIds == null || resumeIds.isEmpty()) {
            return stats;
        }
        for (Long resumeId : resumeIds) {
            if (resumeId == null) {
                continue;
            }
            List<ResumeVersion> rows = versions.findByResume(userId, resumeId);
            if (rows.isEmpty()) {
                continue; // 与 JDBC 一致：没有版本的简历不出现在 Map 中
            }
            int latestNo = 0;
            Instant lastAt = null;
            for (ResumeVersion row : rows) {
                if (row.versionNo() > latestNo) {
                    latestNo = row.versionNo();
                }
                if (lastAt == null || row.createdAt().isAfter(lastAt)) {
                    lastAt = row.createdAt();
                }
            }
            stats.put(resumeId, new VersionStats(rows.size(), latestNo, lastAt));
        }
        return stats;
    }

    @Override
    public Map<Long, EvidenceStats> evidenceStatsByVersion(long userId, Collection<Long> versionIds) {
        Map<Long, EvidenceStats> stats = new HashMap<>();
        if (versionIds == null || versionIds.isEmpty()) {
            return stats;
        }
        for (Long versionId : versionIds) {
            if (versionId == null) {
                continue;
            }
            List<ClaimEvidence> rows = evidence.findCurrentByResumeVersion(userId, versionId);
            if (rows.isEmpty()) {
                continue;
            }
            Set<String> claimIds = new LinkedHashSet<>();
            for (ClaimEvidence row : rows) {
                claimIds.add(row.claimId());
            }
            stats.put(versionId, new EvidenceStats(rows.size(), claimIds.size()));
        }
        return stats;
    }
}
