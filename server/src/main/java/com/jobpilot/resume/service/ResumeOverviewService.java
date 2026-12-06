package com.jobpilot.resume.service;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;

import com.jobpilot.resume.domain.Resume;
import com.jobpilot.resume.domain.ResumeVersion;
import com.jobpilot.resume.repository.ResumeStatsRepository;

/**
 * 简历只读视图组装（E.12）。
 *
 * <p><b>职责</b>：把"简历/版本"与"版本数、证据数、事实数"这些<b>跨表统计</b>
 * 组合成页面可直接渲染的形状。<b>不做任何业务写操作</b>，也不改变
 * {@link ResumeService} 的任何语义——后者仍然是唯一的读写入口。
 *
 * <p><b>为什么不让 ResumeService 自己统计</b>：
 * <ol>
 *   <li>统计是"展示需要"，不是领域规则；混进 ResumeService 会让
 *       "上传/编辑"链路上多一个与一致性无关的依赖；</li>
 *   <li>统计必须批量（{@link ResumeStatsRepository} 的两个批量方法），
 *       逐条统计会退化为 N+1；</li>
 *   <li>保持 ResumeService 现有构造签名不变，避免为了展示字段去改
 *       已有的上传/编辑测试装配。</li>
 * </ol>
 *
 * <p><b>隔离</b>：所有方法都只接收调用方已确认的 {@code userId}，
 * 且底层每个查询都带该 userId；跨用户 id 在这里表现为
 * {@code RESUME_NOT_FOUND}（由 {@link ResumeService} 抛出），不会返回空壳对象。
 */
public class ResumeOverviewService {

    private final ResumeService resumeService;

    private final ResumeStatsRepository stats;

    public ResumeOverviewService(ResumeService resumeService, ResumeStatsRepository stats) {
        this.resumeService = Objects.requireNonNull(resumeService, "resumeService 不能为 null");
        this.stats = Objects.requireNonNull(stats, "stats 不能为 null");
    }

    /** 简历列表 + 版本统计（一次 GROUP BY，不做逐条查询）。 */
    public List<ResumeOverview> list(long userId) {
        List<Resume> resumes = resumeService.list(userId);
        if (resumes.isEmpty()) {
            return List.of();
        }
        Map<Long, ResumeStatsRepository.VersionStats> byResume = stats.versionStatsByResume(
                userId, resumes.stream().map(Resume::id).toList());
        List<ResumeOverview> result = new ArrayList<>(resumes.size());
        for (Resume resume : resumes) {
            result.add(new ResumeOverview(resume,
                    byResume.getOrDefault(resume.id(), ResumeStatsRepository.VersionStats.EMPTY)));
        }
        return List.copyOf(result);
    }

    /** 单份简历 + 版本统计（详情页与列表口径一致）。 */
    public ResumeOverview detail(long userId, long resumeId) {
        Resume resume = resumeService.requireResume(userId, resumeId);
        Map<Long, ResumeStatsRepository.VersionStats> byResume = stats.versionStatsByResume(
                userId, List.of(resumeId));
        return new ResumeOverview(resume,
                byResume.getOrDefault(resumeId, ResumeStatsRepository.VersionStats.EMPTY));
    }

    /**
     * 版本列表 + 是否当前版本 + 证据/事实统计。
     *
     * <p>"是否当前版本"取自 {@code resumes.current_version_id}（领域已有的当前版本指针），
     * 不按"版本号最大"推断——两者在正常流程下一致，但指针才是权威，
     * 前端不得自行推算。
     */
    public List<VersionOverview> versions(long userId, long resumeId) {
        Resume resume = resumeService.requireResume(userId, resumeId);
        List<ResumeVersion> versions = resumeService.listVersions(userId, resumeId);
        if (versions.isEmpty()) {
            return List.of();
        }
        Map<Long, ResumeStatsRepository.EvidenceStats> byVersion = stats.evidenceStatsByVersion(
                userId, versions.stream().map(ResumeVersion::id).toList());
        List<VersionOverview> result = new ArrayList<>(versions.size());
        for (ResumeVersion version : versions) {
            ResumeStatsRepository.EvidenceStats evidenceStats = byVersion.getOrDefault(
                    version.id(), ResumeStatsRepository.EvidenceStats.EMPTY);
            result.add(new VersionOverview(
                    version,
                    resume.currentVersionId() != null && resume.currentVersionId() == version.id(),
                    evidenceStats));
        }
        return List.copyOf(result);
    }

    /** 简历 + 版本统计。 */
    public record ResumeOverview(
            Resume resume,
            int versionCount,
            Integer latestVersionNo,
            Instant lastVersionAt) {

        ResumeOverview(Resume resume, ResumeStatsRepository.VersionStats versionStats) {
            this(resume,
                    versionStats.versionCount(),
                    versionStats.latestVersionNo(),
                    versionStats.lastVersionAt());
        }
    }

    /** 版本 + 是否当前版本 + 证据统计。 */
    public record VersionOverview(
            ResumeVersion version,
            boolean current,
            int evidenceCount,
            int claimCount) {

        VersionOverview(ResumeVersion version, boolean current,
                ResumeStatsRepository.EvidenceStats evidenceStats) {
            this(version, current,
                    evidenceStats.evidenceCount(), evidenceStats.claimCount());
        }
    }
}
