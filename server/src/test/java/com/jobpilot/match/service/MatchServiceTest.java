package com.jobpilot.match.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.List;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import tools.jackson.databind.json.JsonMapper;

import com.jobpilot.common.api.ApiErrorCode;
import com.jobpilot.common.exception.BusinessException;
import com.jobpilot.job.domain.Job;
import com.jobpilot.job.domain.JobLifecycleStatus;
import com.jobpilot.job.repository.InMemoryJobRepository;
import com.jobpilot.match.api.MatchViews;
import com.jobpilot.match.domain.MatchVerdict;
import com.jobpilot.match.domain.MatchWeights;
import com.jobpilot.match.domain.RequirementCategory;
import com.jobpilot.match.domain.RequirementLevel;
import com.jobpilot.match.engine.MatchingEngine;
import com.jobpilot.match.fact.InMemoryResumeEvidenceSource;
import com.jobpilot.match.parse.RequirementExtractor;
import com.jobpilot.match.parse.StubRequirementExtractor;
import com.jobpilot.match.repository.InMemoryJobMatchRepository;

/**
 * 匹配服务测试（E.4-A）。
 *
 * <p>覆盖提示词要求的关键场景：隔离、越权、失败不产生记录、重复匹配、
 * AI 未配置时 fail-closed、列表分页与过滤。
 */
class MatchServiceTest {

    private static final long OWNER = 7L;

    private static final long OTHER = 8L;

    private static final String JD = """
            任职要求：
            1. 熟悉 Java 与 Spring Boot
            2. 5 年以上后端开发经验
            """;

    private static final String RESUME = "6 年 Java 后端开发经验，熟悉 Spring Boot";

    private final InMemoryJobRepository jobs = new InMemoryJobRepository();

    private final InMemoryJobMatchRepository matches = new InMemoryJobMatchRepository();

    private final InMemoryResumeEvidenceSource evidence = new InMemoryResumeEvidenceSource();

    private MatchService service;

    private StubRequirementExtractor extractor;

    private Job job;

    @BeforeEach
    void setUp() {
        job = jobs.insert(new com.jobpilot.job.repository.JobRepository.NewJob(
                OWNER, "manual", null, "dedupe-" + System.nanoTime(),
                "后端工程师", "某公司", "某公司", "重庆", null, JD, "b".repeat(64),
                JobLifecycleStatus.ACTIVE, null));
        evidence.seed(OWNER, 1L, 11L, 1, RESUME);
        extractor = new StubRequirementExtractor(List.of(
                new StubRequirementExtractor.Spec("熟悉 Java 与 Spring Boot",
                        RequirementCategory.SKILL, RequirementLevel.REQUIRED,
                        List.of("java", "spring boot"), null, null),
                new StubRequirementExtractor.Spec("5 年以上后端开发经验",
                        RequirementCategory.EXPERIENCE, RequirementLevel.REQUIRED,
                        List.of(), 5, null)));
        service = buildService(extractor, matches);
    }

    private MatchService buildService(
            RequirementExtractor requirementExtractor,
            InMemoryJobMatchRepository repository) {
        MatchWeights weights = MatchWeights.mvpDefault();
        return new MatchService(
                jobs, evidence, requirementExtractor, repository,
                new MatchingEngine(weights), new MatchReportCodec(JsonMapper.builder().build()),
                weights);
    }

    // ------------------------------------------------------------------
    // E.5-B：历史快照不可变——后续证据/事实变化不改变既有匹配报告
    // ------------------------------------------------------------------

    @Test
    @DisplayName("历史快照不可变：简历内容后续被替换，既有报告逐字不变（含证据文本）")
    void existingMatchIsImmutableAfterEvidenceChanges() {
        MatchViews.Detail created = service.create(OWNER,
                new MatchService.CreateCommand(1L, 11L, job.id()));

        // 事后：同一简历版本被替换成完全不同的内容（模拟"修改简历/事实演进"）
        evidence.seed(OWNER, 1L, 11L, 1, "彻底重写过的另一份简历，不再包含任何 Java 经验描述");

        MatchViews.Detail read = service.detail(OWNER, created.id());

        // 报告是落库时的 JSON 快照：逐条要求、证据文本、分数、结论全部原样保留
        assertThat(read.report().requirements())
                .usingRecursiveComparison()
                .isEqualTo(created.report().requirements());
        assertThat(read.report().scoreTotal()).isEqualTo(created.report().scoreTotal());
        assertThat(read.report().overallVerdict()).isEqualTo(created.report().overallVerdict());
        assertThat(read.report().dimensions())
                .usingRecursiveComparison()
                .isEqualTo(created.report().dimensions());
    }

    // ------------------------------------------------------------------
    // 正常路径
    // ------------------------------------------------------------------

    @Test
    @DisplayName("创建匹配：返回落库后的报告，含逐条判定与证据")
    void create_returnsPersistedReport() {
        MatchViews.Detail detail = service.create(OWNER,
                new MatchService.CreateCommand(1L, 11L, job.id()));

        assertThat(detail.id()).isPositive();
        assertThat(detail.report().requirements()).hasSize(2);
        assertThat(detail.report().requirements())
                .allSatisfy(item -> assertThat(item.evidence()).isNotEmpty());
        assertThat(detail.report().scoreTotal()).isBetween(
                java.math.BigDecimal.ZERO, new java.math.BigDecimal("100"));
        assertThat(detail.report().overallVerdict()).isNotBlank();
        assertThat(matches.size()).isEqualTo(1);
    }

    @Test
    @DisplayName("创建后可按 id 读回同一份报告（JSON 编解码可逆）")
    void createThenRead_roundTripsThroughJson() {
        MatchViews.Detail created = service.create(OWNER,
                new MatchService.CreateCommand(1L, 11L, job.id()));
        MatchViews.Detail read = service.detail(OWNER, created.id());

        assertThat(read.report().scoreTotal()).isEqualTo(created.report().scoreTotal());
        assertThat(read.report().overallVerdict()).isEqualTo(created.report().overallVerdict());
        assertThat(read.report().requirements()).hasSize(created.report().requirements().size());
        assertThat(read.report().requirements().get(0).evidence().get(0).text())
                .isEqualTo(created.report().requirements().get(0).evidence().get(0).text());
    }

    @Test
    @DisplayName("重复匹配同一组合：409 40905，且不新增记录")
    void duplicate_isConflict() {
        service.create(OWNER, new MatchService.CreateCommand(1L, 11L, job.id()));

        assertThatThrownBy(() -> service.create(OWNER,
                new MatchService.CreateCommand(1L, 11L, job.id())))
                .isInstanceOf(BusinessException.class)
                .satisfies(ex -> assertThat(((BusinessException) ex).errorCode())
                        .isEqualTo(ApiErrorCode.MATCH_ALREADY_EXISTS));
        assertThat(matches.size()).isEqualTo(1);
    }

    @Test
    @DisplayName("列表：只返回本人记录，可按职位过滤，分页信息正确")
    void list_isIsolatedAndFilterable() {
        service.create(OWNER, new MatchService.CreateCommand(1L, 11L, job.id()));

        MatchViews.Page own = service.list(OWNER, null, 1, 20);
        assertThat(own.total()).isEqualTo(1);
        assertThat(own.totalPages()).isEqualTo(1);
        assertThat(own.items().get(0).jobId()).isEqualTo(job.id());

        MatchViews.Page filtered = service.list(OWNER, job.id(), 1, 20);
        assertThat(filtered.total()).isEqualTo(1);

        MatchViews.Page other = service.list(OTHER, null, 1, 20);
        assertThat(other.total()).isZero();
        assertThat(other.items()).isEmpty();
    }

    // ------------------------------------------------------------------
    // 隔离与越权
    // ------------------------------------------------------------------

    @Test
    @DisplayName("职位属于他人：404 40405（不泄露存在性）")
    void jobOfOtherUser_isNotFound() {
        assertThatThrownBy(() -> service.create(OTHER,
                new MatchService.CreateCommand(1L, 11L, job.id())))
                .isInstanceOf(BusinessException.class)
                .satisfies(ex -> assertThat(((BusinessException) ex).errorCode())
                        .isEqualTo(ApiErrorCode.JOB_NOT_FOUND));
    }

    @Test
    @DisplayName("简历版本不属于该用户：404 40404")
    void resumeVersionOfOtherUser_isNotFound() {
        assertThatThrownBy(() -> service.create(OWNER,
                new MatchService.CreateCommand(1L, 99L, job.id())))
                .isInstanceOf(BusinessException.class)
                .satisfies(ex -> assertThat(((BusinessException) ex).errorCode())
                        .isEqualTo(ApiErrorCode.RESUME_VERSION_NOT_FOUND));
    }

    @Test
    @DisplayName("读取他人匹配结果：404 40406")
    void detailOfOtherUser_isNotFound() {
        MatchViews.Detail created = service.create(OWNER,
                new MatchService.CreateCommand(1L, 11L, job.id()));

        assertThatThrownBy(() -> service.detail(OTHER, created.id()))
                .isInstanceOf(BusinessException.class)
                .satisfies(ex -> assertThat(((BusinessException) ex).errorCode())
                        .isEqualTo(ApiErrorCode.MATCH_NOT_FOUND));
    }

    // ------------------------------------------------------------------
    // 失败路径（不得产生记录）
    // ------------------------------------------------------------------

    @Test
    @DisplayName("职位没有 JD：422，且不写记录")
    void blankJd_isUnprocessable() {
        Job withoutJd = jobs.insert(new com.jobpilot.job.repository.JobRepository.NewJob(
                OWNER, "manual", null, "dedupe-empty", "职位", "公司", "公司", null, null,
                "   ", null, JobLifecycleStatus.ACTIVE, null));

        assertThatThrownBy(() -> service.create(OWNER,
                new MatchService.CreateCommand(1L, 11L, withoutJd.id())))
                .isInstanceOf(BusinessException.class)
                .satisfies(ex -> assertThat(((BusinessException) ex).errorCode())
                        .isEqualTo(ApiErrorCode.BUSINESS_ERROR));
        assertThat(matches.size()).isZero();
    }

    @Test
    @DisplayName("AI 未配置/不可用：503，且不写记录（不伪造成功）")
    void extractorUnavailable_is503WithoutRecord() {
        MatchService broken = buildService(
                StubRequirementExtractor.failing("requirement_extractor_not_configured"), matches);

        assertThatThrownBy(() -> broken.create(OWNER,
                new MatchService.CreateCommand(1L, 11L, job.id())))
                .isInstanceOf(BusinessException.class)
                .satisfies(ex -> assertThat(((BusinessException) ex).errorCode())
                        .isEqualTo(ApiErrorCode.DEPENDENCY_UNAVAILABLE));
        assertThat(matches.size()).isZero();
    }

    @Test
    @DisplayName("JD 无法提取：422（用户输入问题）")
    void invalidJd_isUnprocessable() {
        MatchService broken = buildService(StubRequirementExtractor.failing("invalid_jd"), matches);

        assertThatThrownBy(() -> broken.create(OWNER,
                new MatchService.CreateCommand(1L, 11L, job.id())))
                .isInstanceOf(BusinessException.class)
                .satisfies(ex -> assertThat(((BusinessException) ex).errorCode())
                        .isEqualTo(ApiErrorCode.BUSINESS_ERROR));
    }

    @Test
    @DisplayName("数据库写入失败：异常向上传播，不返回成功")
    void persistenceFailure_propagates() {
        matches.failNextInsert = true;

        assertThatThrownBy(() -> service.create(OWNER,
                new MatchService.CreateCommand(1L, 11L, job.id())))
                .isInstanceOf(IllegalStateException.class);
        assertThat(matches.size()).isZero();
    }

    @Test
    @DisplayName("分页参数越界：400 40001")
    void invalidPaging_isBadRequest() {
        assertThatThrownBy(() -> service.list(OWNER, null, 0, 20))
                .isInstanceOf(BusinessException.class)
                .satisfies(ex -> assertThat(((BusinessException) ex).errorCode())
                        .isEqualTo(ApiErrorCode.INVALID_ARGUMENT));
        assertThatThrownBy(() -> service.list(OWNER, null, 1, 500))
                .isInstanceOf(BusinessException.class)
                .satisfies(ex -> assertThat(((BusinessException) ex).errorCode())
                        .isEqualTo(ApiErrorCode.INVALID_ARGUMENT));
    }

    @Test
    @DisplayName("报告结论与逐条判定一致：必需项不满足 → 整体 not_matched")
    void overallVerdictMatchesRequirements() {
        MatchViews.Detail detail = service.create(OWNER,
                new MatchService.CreateCommand(1L, 11L, job.id()));
        boolean hasNotMatched = detail.report().requirements().stream()
                .anyMatch(item -> "not_matched".equals(item.verdict())
                        && "required".equals(item.level()));
        if (hasNotMatched) {
            assertThat(detail.report().overallVerdict())
                    .isEqualTo(MatchVerdict.NOT_MATCHED.dbValue());
        }
    }

    @Test
    @DisplayName("未配置提取器的 Bean：extract 永远失败（不做空要求伪成功）")
    void disabledExtractorAlwaysFails() {
        var result = RequirementExtractor.disabled().extract(OWNER, JD, "职位");
        assertThat(result.succeeded()).isFalse();
        assertThat(result.failureReason()).isEqualTo("requirement_extractor_not_configured");
        assertThat(result.requirements()).isEmpty();
    }
}
