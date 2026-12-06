package com.jobpilot.match.service;

import static org.assertj.core.api.Assertions.assertThat;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.Optional;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import com.jobpilot.job.domain.Job;
import com.jobpilot.job.domain.JobLifecycleStatus;
import com.jobpilot.job.repository.InMemoryJobRepository;
import com.jobpilot.job.repository.JobRepository;
import com.jobpilot.match.api.MatchViews;
import com.jobpilot.resume.domain.Resume;
import com.jobpilot.resume.domain.ResumeFileType;
import com.jobpilot.resume.domain.ResumeParseStatus;
import com.jobpilot.resume.domain.ResumeSource;
import com.jobpilot.resume.domain.ResumeVersion;
import com.jobpilot.resume.repository.InMemoryResumeRepository;
import com.jobpilot.resume.repository.InMemoryResumeVersionRepository;
import com.jobpilot.resume.repository.ResumeRepository;

/**
 * 匹配结果名称装配测试（E.14）。
 *
 * <p>三件事必须成立：
 * <ol>
 *   <li><b>只补名称</b>：分数、判定、时间等评分产物一律原样返回（本类不碰评分）；</li>
 *   <li><b>租户隔离</b>：他人资源取不到名称 → 字段为 {@code null}，绝不用 id 冒充或泄露标题；</li>
 *   <li><b>同页去重</b>：同一职位/版本只查一次（否则历史页会退化成 N+1）。</li>
 * </ol>
 */
class MatchNamingServiceTest {

    private static final long USER = 7L;

    private static final long OTHER = 8L;

    private CountingJobRepository jobs;

    private InMemoryResumeRepository resumes;

    private InMemoryResumeVersionRepository versions;

    private MatchNamingService service;

    @BeforeEach
    void setUp() {
        jobs = new CountingJobRepository(new InMemoryJobRepository());
        resumes = new InMemoryResumeRepository();
        versions = new InMemoryResumeVersionRepository();
        service = new MatchNamingService(jobs, versions, resumes);
    }

    @Test
    @DisplayName("分页历史：补上职位/简历名称与版本号，分数与判定原样保留")
    void enrichPageFillsNamesAndKeepsScores() {
        long jobId = seedJob(USER, "后端工程师");
        Resume resume = seedResume(USER, "张三-后端-2026");
        ResumeVersion version = versions.create(USER, resume.id(), 1, "正文", ResumeSource.PARSE);

        MatchViews.Page page = new MatchViews.Page(List.of(
                summary(1L, jobId, version.id(), "72.5", "matched"),
                summary(2L, jobId, version.id(), "40.0", "partially_matched")),
                1, 20, 2, 1);

        MatchViews.Page enriched = service.enrich(USER, page);

        assertThat(enriched.items()).hasSize(2);
        MatchViews.Summary first = enriched.items().get(0);
        assertThat(first.jobTitle()).isEqualTo("后端工程师");
        assertThat(first.resumeId()).isEqualTo(resume.id());
        assertThat(first.resumeVersionNo()).isEqualTo(1);
        assertThat(first.resumeTitle()).isEqualTo("张三-后端-2026");
        // 评分产物一字未动
        assertThat(first.scoreTotal()).isEqualByComparingTo("72.5");
        assertThat(first.verdict()).isEqualTo("matched");
        assertThat(enriched.items().get(1).scoreTotal()).isEqualByComparingTo("40.0");
        assertThat(enriched.items().get(1).verdict()).isEqualTo("partially_matched");
        // 分页元信息保留
        assertThat(enriched.total()).isEqualTo(2);
        assertThat(enriched.page()).isEqualTo(1);
    }

    @Test
    @DisplayName("分页历史：同一职位/版本在一页内只查一次（去重，避免 N+1）")
    void enrichPageQueriesEachEntityOnce() {
        long jobId = seedJob(USER, "后端工程师");
        Resume resume = seedResume(USER, "简历");
        ResumeVersion version = versions.create(USER, resume.id(), 1, "正文", ResumeSource.PARSE);

        MatchViews.Page page = new MatchViews.Page(List.of(
                summary(1L, jobId, version.id(), "60.0", "matched"),
                summary(2L, jobId, version.id(), "50.0", "matched"),
                summary(3L, jobId, version.id(), "40.0", "matched")),
                1, 20, 3, 1);

        service.enrich(USER, page);

        assertThat(jobs.findByIdCalls).isEqualTo(1);
    }

    @Test
    @DisplayName("他人的职位/简历取不到名称：字段为 null（不泄露标题，也不用 id 冒充）")
    void enrichPageDoesNotLeakForeignNames() {
        long foreignJobId = seedJob(OTHER, "别人的职位");
        Resume foreignResume = seedResume(OTHER, "别人的简历");
        ResumeVersion foreignVersion = versions.create(
                OTHER, foreignResume.id(), 1, "正文", ResumeSource.PARSE);

        MatchViews.Page page = new MatchViews.Page(List.of(
                summary(1L, foreignJobId, foreignVersion.id(), "60.0", "matched")),
                1, 20, 1, 1);

        MatchViews.Summary enriched = service.enrich(USER, page).items().get(0);

        assertThat(enriched.jobTitle()).isNull();
        assertThat(enriched.resumeId()).isNull();
        assertThat(enriched.resumeVersionNo()).isNull();
        assertThat(enriched.resumeTitle()).isNull();
        // 分数与判定仍原样返回（名称缺失不影响结论展示）
        assertThat(enriched.scoreTotal()).isEqualByComparingTo("60.0");
        assertThat(enriched.verdict()).isEqualTo("matched");
    }

    @Test
    @DisplayName("空页直接返回原对象（不发起任何查询）")
    void emptyPageIsReturnedAsIs() {
        MatchViews.Page page = new MatchViews.Page(List.of(), 1, 20, 0, 0);

        assertThat(service.enrich(USER, page)).isSameAs(page);
        assertThat(jobs.findByIdCalls).isZero();
    }

    // ------------------------------------------------------------------
    // 辅助
    // ------------------------------------------------------------------

    private long seedJob(long userId, String title) {
        return jobs.insert(new JobRepository.NewJob(
                userId, "manual", null, "dedupe-" + System.nanoTime(), title, "某公司", "某公司",
                "重庆", null, "JD 文本", "d".repeat(64), JobLifecycleStatus.ACTIVE, null)).id();
    }

    private Resume seedResume(long userId, String title) {
        return resumes.insert(new ResumeRepository.NewResume(
                userId, title, "users/" + userId + "/a.docx", ResumeFileType.DOCX,
                "a".repeat(64), ResumeParseStatus.SUCCEEDED));
    }

    private static MatchViews.Summary summary(
            long id, long jobId, long versionId, String score, String verdict) {
        return new MatchViews.Summary(id, jobId, null, null, versionId, null, null,
                new BigDecimal(score), verdict, "match-v1", "w1",
                Instant.parse("2026-11-30T12:00:00Z").toString());
    }

    /** 计数装饰器：只关心 {@code findByIdAndUserId} 的调用次数（验证去重）。 */
    static class CountingJobRepository implements JobRepository {

        private final JobRepository delegate;

        int findByIdCalls;

        CountingJobRepository(JobRepository delegate) {
            this.delegate = delegate;
        }

        @Override
        public Job insert(NewJob newJob) {
            return delegate.insert(newJob);
        }

        @Override
        public Optional<Job> findByIdAndUserId(long id, long userId) {
            findByIdCalls++;
            return delegate.findByIdAndUserId(id, userId);
        }

        @Override
        public Page findByUserId(long userId, Query query) {
            return delegate.findByUserId(userId, query);
        }

        @Override
        public Optional<Job> findByUserIdAndDedupeKey(long userId, String dedupeKey) {
            return delegate.findByUserIdAndDedupeKey(userId, dedupeKey);
        }

        @Override
        public void updateContent(long userId, long jobId, ContentUpdate update) {
            delegate.updateContent(userId, jobId, update);
        }

        @Override
        public void updateStatus(long userId, long jobId, JobLifecycleStatus status) {
            delegate.updateStatus(userId, jobId, status);
        }
    }
}
