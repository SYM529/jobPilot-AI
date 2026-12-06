package com.jobpilot.match.service;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;

import com.jobpilot.job.domain.Job;
import com.jobpilot.job.repository.JobRepository;
import com.jobpilot.match.api.MatchViews;
import com.jobpilot.resume.domain.Resume;
import com.jobpilot.resume.domain.ResumeVersion;
import com.jobpilot.resume.repository.ResumeRepository;
import com.jobpilot.resume.repository.ResumeVersionRepository;

/**
 * 匹配结果的<b>展示名称装配</b>（E.14）。
 *
 * <h2>为什么单独一个服务</h2>
 * <p>匹配记录（{@code job_matches}）只保存 {@code job_id / resume_version_id} 与报告 JSON，
 * <b>不保存职位标题与简历标题</b>——这是对的：名称会随改名变化，而匹配结论不应因改名而变。
 * 但页面必须显示名称（历史列表只显示 id 基本不可读），因此名称在<b>读路径</b>上装配。
 *
 * <p>把它放在独立类而不是塞进 {@link MatchService}，是为了让评分/判定链路
 * （{@code create} 的引擎调用、报告编解码）与被展示的元信息彻底分离：
 * 本类<b>只读</b>、<b>不参与任何评分或判定</b>，也不改变 {@link MatchService} 的依赖图。
 *
 * <h2>隔离</h2>
 * <p>三次查库全部带 {@code userId}（{@code findByIdAndUserId} / {@code findByIdAndUser}）。
 * 如果匹配记录引用了不属于当前用户的职位/简历（理论上不该发生），这里取不到名称，
 * 字段为 {@code null}——<b>不会</b>把别人的标题泄露出来。绝不用 id 字符串冒充标题。
 *
 * <h2>查询代价（如实说明）</h2>
 * <p>不引入新的仓储批量方法，改为在<b>单次请求内按 id 去重</b>：
 * 同一页里 N 条记录通常只涉及少数职位/简历，去重后每个实体各一次主键查询。
 * 最坏情况（每行都不同）仍是 O(页大小) 次查询，页大小上限 100。
 * 这属于<b>展示开销</b>，不影响匹配正确性；若后续页变大，应改为真正的 IN 批量查询。
 */
public class MatchNamingService {

    private final JobRepository jobs;

    private final ResumeVersionRepository versions;

    private final ResumeRepository resumes;

    public MatchNamingService(
            JobRepository jobs, ResumeVersionRepository versions, ResumeRepository resumes) {
        this.jobs = Objects.requireNonNull(jobs, "jobs 不能为 null");
        this.versions = Objects.requireNonNull(versions, "versions 不能为 null");
        this.resumes = Objects.requireNonNull(resumes, "resumes 不能为 null");
    }

    /** 为分页历史装配名称（分数、判定、时间原样保留）。 */
    public MatchViews.Page enrich(long userId, MatchViews.Page page) {
        Objects.requireNonNull(page, "page 不能为 null");
        if (page.items().isEmpty()) {
            return page;
        }
        Names names = new Names(userId);
        List<MatchViews.Summary> items = new ArrayList<>(page.items().size());
        for (MatchViews.Summary item : page.items()) {
            items.add(names.apply(item));
        }
        return new MatchViews.Page(items, page.page(), page.pageSize(),
                page.total(), page.totalPages());
    }

    /** 为单个报告装配名称。 */
    public MatchViews.Detail enrich(long userId, MatchViews.Detail detail) {
        Objects.requireNonNull(detail, "detail 不能为 null");
        Names names = new Names(userId);
        String jobTitle = names.jobTitle(detail.jobId());
        String resumeTitle = names.resumeTitleOfVersion(detail.resumeVersionId());
        return detail.withNames(jobTitle, resumeTitle);
    }

    /** 请求内缓存：同一职位/版本只查一次。 */
    private final class Names {

        private final long userId;

        private final Map<Long, Optional<String>> jobTitles = new HashMap<>();

        private final Map<Long, Optional<ResumeVersion>> versionRows = new HashMap<>();

        private final Map<Long, Optional<String>> resumeTitles = new HashMap<>();

        private Names(long userId) {
            this.userId = userId;
        }

        private MatchViews.Summary apply(MatchViews.Summary item) {
            Optional<ResumeVersion> version = version(item.resumeVersionId());
            Long resumeId = version.map(ResumeVersion::resumeId).orElse(null);
            Integer versionNo = version.map(ResumeVersion::versionNo).orElse(null);
            String resumeTitle = resumeId == null ? null : resumeTitle(resumeId);
            return item.withNames(jobTitle(item.jobId()), resumeId, versionNo, resumeTitle);
        }

        private String jobTitle(long jobId) {
            return jobTitles.computeIfAbsent(jobId,
                    id -> jobs.findByIdAndUserId(id, userId).map(Job::title)).orElse(null);
        }

        private Optional<ResumeVersion> version(long versionId) {
            return versionRows.computeIfAbsent(versionId,
                    id -> versions.findByIdAndUser(id, userId));
        }

        private String resumeTitleOfVersion(long versionId) {
            Optional<ResumeVersion> version = version(versionId);
            return version.map(ResumeVersion::resumeId).map(this::resumeTitle).orElse(null);
        }

        private String resumeTitle(long resumeId) {
            return resumeTitles.computeIfAbsent(resumeId,
                    id -> resumes.findByIdAndUserId(id, userId).map(Resume::title)).orElse(null);
        }
    }
}
