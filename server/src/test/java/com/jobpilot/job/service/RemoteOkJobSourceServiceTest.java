package com.jobpilot.job.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import com.jobpilot.common.api.ApiErrorCode;
import com.jobpilot.common.exception.BusinessException;
import com.jobpilot.job.domain.Job;
import com.jobpilot.job.repository.InMemoryJobProvenanceRepository;
import com.jobpilot.job.repository.InMemoryJobRepository;

/**
 * P1-6 RemoteOK 职位源服务单测（不打外网：注入固定 feed；导入用真实 JobService + 内存仓储）。
 */
class RemoteOkJobSourceServiceTest {

    static final long OWNER = 7L;

    /** 固定 RemoteOK 结构样例：含 legal notice、HTML/script、重复标签、无描述、非法 URL。 */
    static final String FEED = """
            [
              {"last_updated":"2026-12-19T00:00:00Z","legal":"See https://remoteok.com/api for terms"},
              {"id":100,"position":"Senior Java Backend Engineer","company":"Acme",
               "location":"Remote","tags":["java","backend","spring","java"],
               "salary_min":100000,"salary_max":120000,
               "date":"2026-12-10T00:00:00+00:00",
               "url":"https://remoteok.com/remote-jobs/100",
               "description":"<p>Java and Spring Boot and MySQL</p><script>evil()</script>"},
              {"id":200,"position":"Python Data Engineer","company":"Beta",
               "location":"US Only","tags":["python","data"],
               "salary_min":0,"salary_max":0,
               "date":"2026-12-01T00:00:00+00:00",
               "url":"https://remoteok.com/remote-jobs/200",
               "description":"<p>Python SQL pipelines</p>"},
              {"id":300,"position":"Product Manager","company":"Gamma",
               "location":"","tags":["product"],
               "date":"2026-12-05T00:00:00+00:00",
               "url":"https://remoteok.com/remote-jobs/300",
               "description":"<ul><li>Roadmaps</li><li>Work with java teams</li></ul>"},
              {"id":400,"position":"No Description Job","company":"Delta","tags":["x"],
               "description":"","url":"https://remoteok.com/remote-jobs/400"},
              {"id":500,"position":"Bad Url Job","company":"Echo","tags":["misc"],
               "url":"javascript:alert(1)","description":"<p>something</p>"}
            ]
            """;

    private InMemoryJobRepository jobs;
    private InMemoryJobProvenanceRepository provenance;
    private JobService jobService;
    private final List<String> fetchedTags = new ArrayList<>();

    @BeforeEach
    void setUp() {
        jobs = new InMemoryJobRepository();
        provenance = new InMemoryJobProvenanceRepository();
        jobService = new JobService(jobs, provenance);
        fetchedTags.clear();
    }

    private RemoteOkJobSourceService service(String feed) {
        return service(feed, Clock.systemUTC());
    }

    private RemoteOkJobSourceService service(String feed, Clock clock) {
        return new RemoteOkJobSourceService(tag -> {
            fetchedTags.add(tag);
            return feed;
        }, clock, jobService);
    }

    @Test
    @DisplayName("搜索：仅保留关键词命中，按粗排分降序；HTML 清洗、标签去重、薪资/地点归一")
    void search_ranksByKeywordHitsAndSanitizes() {
        RemoteOkJobSourceService service = service(FEED);

        RemoteOkJobSourceService.SearchResult result = service.search("Java", 20);

        assertThat(result.source()).isEqualTo("remoteok");
        assertThat(result.keywords()).containsExactly("java");
        assertThat(result.fetchedCount()).isEqualTo(4); // 跳过 legal notice 与无描述条目（400）
        assertThat(result.returnedCount()).isEqualTo(2);
        assertThat(result.candidates()).extracting(RemoteOkJobSourceService.Candidate::candidateId)
                .containsExactly("remoteok:100", "remoteok:300");

        RemoteOkJobSourceService.Candidate top = result.candidates().get(0);
        assertThat(top.roughScore()).isEqualTo(7); // 标题 3 + 标签 3 + 描述 1
        assertThat(top.matchedKeywords()).containsExactly("java");
        assertThat(top.title()).isEqualTo("Senior Java Backend Engineer");
        assertThat(top.company()).isEqualTo("Acme");
        assertThat(top.location()).isEqualTo("Remote");
        assertThat(top.salaryText()).isEqualTo("USD 100000 - 120000");
        assertThat(top.tags()).containsExactly("java", "backend", "spring"); // 去重
        assertThat(top.sourceUrl()).isEqualTo("https://remoteok.com/remote-jobs/100");
        assertThat(top.postedAt()).isEqualTo("2026-12-10T00:00:00+00:00");
        assertThat(top.excerpt()).contains("Java and Spring Boot and MySQL")
                .doesNotContain("<p>").doesNotContain("evil");
        // 列表只给摘要，不带 JD 全文
        assertThat(result.candidates().get(1).roughScore()).isEqualTo(1); // 仅描述命中

        assertThat(result.notice()).contains("不是正式匹配分").contains("不自动投递")
                .doesNotContain("未命中");
        assertThat(fetchedTags).containsExactly("java");
    }

    @Test
    @DisplayName("搜索：多关键词 + limit 截断；关键词合并命中时分数累加")
    void search_multiKeywordAndLimit() {
        RemoteOkJobSourceService service = service(FEED);

        RemoteOkJobSourceService.SearchResult limited = service.search("java, python", 1);
        assertThat(limited.keywords()).containsExactly("java", "python");
        assertThat(limited.returnedCount()).isEqualTo(1);
        assertThat(limited.candidates()).extracting(RemoteOkJobSourceService.Candidate::candidateId)
                .containsExactly("remoteok:100"); // 同为 7 分，按发布时间降序取新

        RemoteOkJobSourceService.SearchResult all = service.search("java，python", 20);
        assertThat(all.returnedCount()).isEqualTo(3);
        assertThat(all.candidates()).extracting(RemoteOkJobSourceService.Candidate::candidateId)
                .containsExactly("remoteok:100", "remoteok:200", "remoteok:300");
        assertThat(all.candidates().get(0).matchedKeywords()).containsExactly("java");
        assertThat(all.candidates().get(1).matchedKeywords()).containsExactly("python");
    }

    @Test
    @DisplayName("搜索：标签检索为空时回退全量列表本地筛选（RemoteOK 标签集有限）")
    void search_tagEmptyFallsBackToFullFeed() {
        RemoteOkJobSourceService service = new RemoteOkJobSourceService(tag -> {
            fetchedTags.add(tag);
            return tag == null ? FEED : "[]";
        }, Clock.systemUTC(), jobService);

        RemoteOkJobSourceService.SearchResult result = service.search("spring", 20);

        assertThat(fetchedTags).containsExactly("spring", null);
        assertThat(result.candidates()).extracting(RemoteOkJobSourceService.Candidate::candidateId)
                .containsExactly("remoteok:100");
        assertThat(result.candidates().get(0).roughScore()).isEqualTo(4); // 标签 3 + 描述 1
    }

    @Test
    @DisplayName("搜索：空结果给可操作提示（不伪造职位）")
    void search_emptyResultHasActionableNotice() {
        RemoteOkJobSourceService service = service(
                "[{\"last_updated\":\"2026-12-19T00:00:00Z\",\"legal\":\"terms\"}]");

        RemoteOkJobSourceService.SearchResult result = service.search("java", 20);

        assertThat(result.fetchedCount()).isEqualTo(0);
        assertThat(result.returnedCount()).isEqualTo(0);
        assertThat(result.candidates()).isEmpty();
        assertThat(result.notice()).contains("未命中").contains("java");
        assertThat(fetchedTags).containsExactly("java", null); // 标签空 → 回退全量
    }

    @Test
    @DisplayName("搜索：非法 URL 的职位不生成外链（sourceUrl=null）")
    void search_dropsNonHttpSourceUrl() {
        RemoteOkJobSourceService service = service(FEED);

        RemoteOkJobSourceService.Candidate badUrl = service.search("something", 20)
                .candidates().get(0);
        assertThat(badUrl.candidateId()).isEqualTo("remoteok:500");
        assertThat(badUrl.sourceUrl()).isNull();
        assertThat(badUrl.location()).isNull();
    }

    @Test
    @DisplayName("搜索：关键词为空/过多/过长，limit<1 → 400 40001")
    void search_invalidArgumentsRejected() {
        RemoteOkJobSourceService service = service(FEED);

        assertThatThrownBy(() -> service.search("  ", 20))
                .isInstanceOf(BusinessException.class)
                .satisfies(ex -> assertThat(((BusinessException) ex).errorCode())
                        .isEqualTo(ApiErrorCode.INVALID_ARGUMENT));
        assertThatThrownBy(() -> service.search("a,b,c,d", 20))
                .isInstanceOf(BusinessException.class)
                .satisfies(ex -> assertThat(((BusinessException) ex).errorCode())
                        .isEqualTo(ApiErrorCode.INVALID_ARGUMENT));
        assertThatThrownBy(() -> service.search("x".repeat(33), 20))
                .isInstanceOf(BusinessException.class)
                .satisfies(ex -> assertThat(((BusinessException) ex).errorCode())
                        .isEqualTo(ApiErrorCode.INVALID_ARGUMENT));
        assertThatThrownBy(() -> service.search("java", 0))
                .isInstanceOf(BusinessException.class)
                .satisfies(ex -> assertThat(((BusinessException) ex).errorCode())
                        .isEqualTo(ApiErrorCode.INVALID_ARGUMENT));
    }

    @Test
    @DisplayName("搜索：源失败/格式异常 → 503 50301（不返回伪造结果）")
    void search_sourceFailureOrBadFeedIs503() {
        RemoteOkJobSourceService failing = new RemoteOkJobSourceService(tag -> {
            throw new BusinessException(ApiErrorCode.DEPENDENCY_UNAVAILABLE,
                    "职位源（RemoteOK）暂时不可用，请稍后重试");
        }, Clock.systemUTC(), jobService);
        assertThatThrownBy(() -> failing.search("java", 20))
                .isInstanceOf(BusinessException.class)
                .satisfies(ex -> assertThat(((BusinessException) ex).errorCode())
                        .isEqualTo(ApiErrorCode.DEPENDENCY_UNAVAILABLE));

        RemoteOkJobSourceService brokenJson = service("{not json");
        assertThatThrownBy(() -> brokenJson.search("java", 20))
                .isInstanceOf(BusinessException.class)
                .satisfies(ex -> assertThat(((BusinessException) ex).errorCode())
                        .isEqualTo(ApiErrorCode.DEPENDENCY_UNAVAILABLE));

        RemoteOkJobSourceService wrongShape = service("{\"jobs\":[]}");
        assertThatThrownBy(() -> wrongShape.search("java", 20))
                .isInstanceOf(BusinessException.class)
                .satisfies(ex -> assertThat(((BusinessException) ex).errorCode())
                        .isEqualTo(ApiErrorCode.DEPENDENCY_UNAVAILABLE));
    }

    @Test
    @DisplayName("导入：命中 5 分钟缓存（不重复抓取）→ 复用 JobService 校验/去重/provenance；重复 409")
    void import_usesCacheAndExistingJobPipeline() {
        RemoteOkJobSourceService service = service(FEED);
        service.search("java", 20);
        assertThat(fetchedTags).hasSize(1);

        JobService.JobDetail detail = service.importCandidate(OWNER, "remoteok:100");

        assertThat(fetchedTags).hasSize(1); // 命中缓存，没有再抓
        Job job = detail.job();
        assertThat(job.title()).isEqualTo("Senior Java Backend Engineer");
        assertThat(job.company()).isEqualTo("Acme");
        assertThat(job.location()).isEqualTo("Remote");
        assertThat(job.salaryText()).isEqualTo("USD 100000 - 120000");
        assertThat(job.sourcePlatform()).isEqualTo("remoteok");
        assertThat(job.sourceUrl()).isEqualTo("https://remoteok.com/remote-jobs/100");
        assertThat(job.jdText()).contains("Java and Spring Boot and MySQL")
                .doesNotContain("<p>").doesNotContain("evil");
        assertThat(detail.provenance()).isNotEmpty(); // 字段来源走既有 create 链路

        assertThatThrownBy(() -> service.importCandidate(OWNER, "remoteok:100"))
                .isInstanceOf(BusinessException.class)
                .satisfies(ex -> assertThat(((BusinessException) ex).errorCode())
                        .isEqualTo(ApiErrorCode.JOB_ALREADY_EXISTS));
    }

    @Test
    @DisplayName("导入：缓存未命中 → 拉全量列表回查并创建（无薪资时 salaryText=null）")
    void import_cacheMissFetchesFullFeed() {
        RemoteOkJobSourceService service = service(FEED);

        JobService.JobDetail detail = service.importCandidate(OWNER, "remoteok:200");

        assertThat(fetchedTags).containsExactly((String) null);
        assertThat(detail.job().title()).isEqualTo("Python Data Engineer");
        assertThat(detail.job().salaryText()).isNull();
        assertThat(detail.job().location()).isEqualTo("US Only");
    }

    @Test
    @DisplayName("导入：缓存过期（>5 分钟）后回查全量列表，仍可导入")
    void import_expiredCacheRefetchesFullFeed() {
        MutableClock clock = new MutableClock(Instant.parse("2026-12-19T00:00:00Z"));
        RemoteOkJobSourceService service = service(FEED, clock);
        service.search("java", 20);
        assertThat(fetchedTags).hasSize(1);

        clock.advanceSeconds(301);
        JobService.JobDetail detail = service.importCandidate(OWNER, "remoteok:100");

        assertThat(fetchedTags).containsExactly("java", null);
        assertThat(detail.job().title()).isEqualTo("Senior Java Backend Engineer");
    }

    @Test
    @DisplayName("导入：candidateId 为空 → 400；未知候选 → 404 40401")
    void import_invalidCandidateId() {
        RemoteOkJobSourceService service = service(FEED);

        assertThatThrownBy(() -> service.importCandidate(OWNER, "  "))
                .isInstanceOf(BusinessException.class)
                .satisfies(ex -> assertThat(((BusinessException) ex).errorCode())
                        .isEqualTo(ApiErrorCode.INVALID_ARGUMENT));

        assertThatThrownBy(() -> service.importCandidate(OWNER, "remoteok:999"))
                .isInstanceOf(BusinessException.class)
                .satisfies(ex -> assertThat(((BusinessException) ex).errorCode())
                        .isEqualTo(ApiErrorCode.NOT_FOUND));
    }

    private static final class MutableClock extends Clock {
        private Instant now;

        MutableClock(Instant start) {
            this.now = start;
        }

        void advanceSeconds(long seconds) {
            now = now.plusSeconds(seconds);
        }

        @Override
        public ZoneId getZone() {
            return ZoneOffset.UTC;
        }

        @Override
        public Clock withZone(ZoneId zone) {
            return this;
        }

        @Override
        public Instant instant() {
            return now;
        }
    }
}
