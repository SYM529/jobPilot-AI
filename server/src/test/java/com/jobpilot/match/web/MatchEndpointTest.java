package com.jobpilot.match.web;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.hasSize;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.nio.charset.StandardCharsets;
import java.util.List;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;

import tools.jackson.databind.json.JsonMapper;

import com.jobpilot.auth.AuthTestFixtures;
import com.jobpilot.auth.config.AuthProperties;
import com.jobpilot.auth.identity.SecurityContextCurrentUserProvider;
import com.jobpilot.auth.token.JwtCodec;
import com.jobpilot.auth.token.JwtKeyRegistry;
import com.jobpilot.job.domain.JobLifecycleStatus;
import com.jobpilot.job.repository.InMemoryJobRepository;
import com.jobpilot.job.repository.JobRepository;
import com.jobpilot.match.domain.MatchWeights;
import com.jobpilot.match.domain.RequirementCategory;
import com.jobpilot.match.domain.RequirementLevel;
import com.jobpilot.match.engine.MatchingEngine;
import com.jobpilot.match.fact.InMemoryResumeEvidenceSource;
import com.jobpilot.match.fact.ResumeEvidenceSource;
import com.jobpilot.match.parse.RequirementExtractor;
import com.jobpilot.match.parse.StubRequirementExtractor;
import com.jobpilot.match.repository.InMemoryJobMatchRepository;
import com.jobpilot.resume.repository.InMemoryResumeRepository;
import com.jobpilot.resume.repository.InMemoryResumeVersionRepository;

import com.jobpilot.match.repository.JobMatchRepository;
import com.jobpilot.match.service.MatchReportCodec;
import com.jobpilot.match.service.MatchService;
import com.jobpilot.user.service.CurrentUserProvider;

/**
 * 匹配端点 HTTP 测试（E.4-A）。
 *
 * <p>真实服务链：Controller → MatchService → 真实引擎/编解码 + 测试替身仓储与提取器。
 * 身份由真实 {@code JwtCodec} 签发的 Bearer 令牌提供（过滤器经生产
 * {@code AuthWebConfiguration} 条件装配）。HTTP 层因此覆盖到
 * "落库后的形状" 与 "未知字段拒绝" 等契约细节。
 *
 * <p>提取器是替身（不是 AI 跑通的证据），AI 真实调用属 BLOCKED（缺密钥）。
 */
@WebMvcTest(
        controllers = {MatchController.class},
        // 过滤器注册为 @ConditionalOnProperty(primary-kid)：属性必须来自 Environment；
        // 密钥值为测试常量（同 AuthEndpointTest 的既有做法）
        properties = {
                "app.auth.jwt.primary-kid=k1",
                "app.auth.jwt.keys.k1=ERERERERERERERERERERERERERERERERERERERERERE="
        })
@Import(MatchEndpointTest.Fixture.class)
class MatchEndpointTest {

    private static final long OWNER = 7L;

    private static final long OTHER = 8L;

    private static final String JD = """
            任职要求：
            1. 熟悉 Java 与 Spring Boot
            2. 5 年以上后端开发经验
            """;

    private static final String RESUME = "6 年 Java 后端开发经验，熟悉 Spring Boot";

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private JwtCodec jwtCodec;

    @Autowired
    private InMemoryJobRepository jobRepository;

    @Autowired
    private InMemoryJobMatchRepository matchRepository;

    @Autowired
    private InMemoryResumeEvidenceSource evidenceSource;

    /** E.14：名称装配需要真实（替身）简历行，才能验证"不伪造标题"。 */
    @Autowired
    private InMemoryResumeRepository resumeRepository;

    @Autowired
    private InMemoryResumeVersionRepository resumeVersionRepository;

    private long jobId;

    @BeforeEach
    void setUp() {
        matchRepository.clear();
        jobRepository.clear();
        evidenceSource.clear();
        resumeRepository.clear();
        resumeVersionRepository.clear();
        jobId = jobRepository.insert(new JobRepository.NewJob(
                OWNER, "manual", null, "dedupe-" + System.nanoTime(),
                "后端工程师", "某公司", "某公司", "重庆", null, JD, "d".repeat(64),
                JobLifecycleStatus.ACTIVE, null)).id();
        evidenceSource.seed(OWNER, 1L, 11L, 1, RESUME);
        // 版本 12：与 JD 完全无关的文本，用于验证"无法计算分数"的契约
        evidenceSource.seed(OWNER, 1L, 12L, 2, "会写一点 Python 脚本");
        // 版本 13（E.4-C1）：经验明确不满足 + Java 证据自相矛盾 → 整体 not_matched，但冲突计数必须保留
        evidenceSource.seed(OWNER, 1L, 13L, 3, "2 年后端开发经验；不熟悉 Java；熟悉 Java");
    }

    // ------------------------------------------------------------------
    // E.14：历史与详情携带职位/简历名称
    // ------------------------------------------------------------------

    @Test
    @DisplayName("E14-6 创建与历史都带职位/简历名称与版本号（名称来自租户内查询）")
    void resultsCarryNames() throws Exception {
        long resumeId = resumeRepository.insert(new com.jobpilot.resume.repository.ResumeRepository
                .NewResume(OWNER, "张三-后端-2026", "users/7/resume.docx",
                        com.jobpilot.resume.domain.ResumeFileType.DOCX, "a".repeat(64),
                        com.jobpilot.resume.domain.ResumeParseStatus.SUCCEEDED)).id();
        long versionId = resumeVersionRepository.create(OWNER, resumeId, 1, RESUME,
                com.jobpilot.resume.domain.ResumeSource.PARSE).id();
        evidenceSource.seed(OWNER, resumeId, versionId, 1, RESUME);

        mockMvc.perform(post("/api/v1/matches")
                        .header("Authorization", bearer(OWNER))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body(resumeId, versionId, jobId)))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.data.jobTitle").value("后端工程师"))
                .andExpect(jsonPath("$.data.resumeTitle").value("张三-后端-2026"));

        mockMvc.perform(get("/api/v1/matches").header("Authorization", bearer(OWNER)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.items[0].jobTitle").value("后端工程师"))
                .andExpect(jsonPath("$.data.items[0].resumeId").value(resumeId))
                .andExpect(jsonPath("$.data.items[0].resumeVersionNo").value(1))
                .andExpect(jsonPath("$.data.items[0].resumeTitle").value("张三-后端-2026"));
    }

    @Test
    @DisplayName("E14-6 取不到名称时字段为 null（不用 id 冒充标题，也不泄露他人数据）")
    void resultsOmitUnknownNames() throws Exception {
        // 证据替身允许"版本存在但简历行不存在"的组合：此时名称必须留空
        mockMvc.perform(post("/api/v1/matches")
                        .header("Authorization", bearer(OWNER))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body(1, 11, jobId)))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.data.jobTitle").value("后端工程师"))
                .andExpect(jsonPath("$.data.resumeTitle").value(org.hamcrest.Matchers.nullValue()));

        mockMvc.perform(get("/api/v1/matches").header("Authorization", bearer(OWNER)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.items[0].resumeTitle")
                        .value(org.hamcrest.Matchers.nullValue()))
                .andExpect(jsonPath("$.data.items[0].resumeVersionNo")
                        .value(org.hamcrest.Matchers.nullValue()));
    }

    private String bearer(long userId) {
        return "Bearer " + jwtCodec.issue(userId);
    }

    private String body(long resumeId, long resumeVersionId, long job) {
        return "{\"resumeId\":" + resumeId + ",\"resumeVersionId\":" + resumeVersionId
                + ",\"jobId\":" + job + "}";
    }

    // ------------------------------------------------------------------
    // 认证
    // ------------------------------------------------------------------

    @Test
    @DisplayName("匿名请求：401 40101（不进入业务逻辑）")
    void anonymous_isRejected() throws Exception {
        mockMvc.perform(post("/api/v1/matches")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body(1, 11, jobId)))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value(40101));
    }

    @Test
    @DisplayName("请求体携带 userId：400（未知字段拒绝，身份不来自请求体）")
    void bodyWithUserId_isRejected() throws Exception {
        mockMvc.perform(post("/api/v1/matches")
                        .header("Authorization", bearer(OWNER))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"resumeId\":1,\"resumeVersionId\":11,\"jobId\":" + jobId
                                + ",\"userId\":8}"))
                .andExpect(status().isBadRequest());
    }

    @Test
    @DisplayName("参数非法：400 40001 + 字段明细")
    void invalidIds_is40001() throws Exception {
        mockMvc.perform(post("/api/v1/matches")
                        .header("Authorization", bearer(OWNER))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body(0, 0, 0)))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(40001))
                .andExpect(jsonPath("$.data.errors[*].field",
                        org.hamcrest.Matchers.hasItems("resumeId", "resumeVersionId", "jobId")));
    }

    // ------------------------------------------------------------------
    // 正常路径
    // ------------------------------------------------------------------

    @Test
    @DisplayName("创建：201 + 报告含总分/维度/逐条判定/证据")
    void create_returnsReport() throws Exception {
        mockMvc.perform(post("/api/v1/matches")
                        .header("Authorization", bearer(OWNER))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body(1, 11, jobId)))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.code").value(0))
                .andExpect(jsonPath("$.data.report.scoreTotal").isNumber())
                .andExpect(jsonPath("$.data.report.overallVerdict").isNotEmpty())
                .andExpect(jsonPath("$.data.report.dimensions", hasSize(6)))
                .andExpect(jsonPath("$.data.report.requirements[0].verdict").isNotEmpty())
                .andExpect(jsonPath("$.data.report.requirements[0].evidence[0].text").isNotEmpty())
                .andExpect(jsonPath("$.data.report.requirements[0].evidence[0].startOffset").isNumber())
                // 不得下发 userId / 简历全文
                .andExpect(jsonPath("$.data.userId").doesNotExist())
                .andExpect(jsonPath("$.data.report.userId").doesNotExist());
    }

    @Test
    @DisplayName("全部证据不足：scoreTotal 为 null（不是 0 分），并给出摘要计数")
    void create_allInsufficient_scoreIsNull() throws Exception {
        mockMvc.perform(post("/api/v1/matches")
                        .header("Authorization", bearer(OWNER))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body(1, 12, jobId)))
                .andExpect(status().isCreated())
                // JSON null：字段存在但值为 null，前端据此显示"无法计算"
                .andExpect(jsonPath("$.data.report.scoreTotal").value(org.hamcrest.Matchers.nullValue()))
                .andExpect(jsonPath("$.data.report.overallVerdict").value("insufficient_evidence"))
                .andExpect(jsonPath("$.data.report.summary.totalRequirements").value(2))
                .andExpect(jsonPath("$.data.report.summary.evaluatedRequirements").value(0))
                .andExpect(jsonPath("$.data.report.summary.insufficientEvidenceCount").value(2));
    }

    @Test
    @DisplayName("E.4-C1：必需项不满足 + 必需项冲突 → not_matched，且冲突计数与明细不被吞掉")
    void create_notMatchedWithConflict_keepsConflictVisible() throws Exception {
        mockMvc.perform(post("/api/v1/matches")
                        .header("Authorization", bearer(OWNER))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body(1, 13, jobId)))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.data.report.overallVerdict").value("not_matched"))
                .andExpect(jsonPath("$.data.report.summary.notMatchedCount").value(1))
                .andExpect(jsonPath("$.data.report.summary.conflictingEvidenceCount").value(1))
                // 冲突条目仍逐条下发（前端据此渲染警示，不依赖整体结论）
                .andExpect(jsonPath("$.data.report.requirements[*].verdict",
                        org.hamcrest.Matchers.hasItem("conflicting_evidence")));
    }

    @Test
    @DisplayName("E.4-C1：scoreTotal 以 JSON number 下发，小数位不超过 3（前端无需解析字符串）")
    void create_scoreIsPlainNumberWithAtMostThreeDecimals() throws Exception {
        String json = mockMvc.perform(post("/api/v1/matches")
                        .header("Authorization", bearer(OWNER))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body(1, 11, jobId)))
                .andExpect(status().isCreated())
                .andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8);

        // 不得序列化成字符串（"61.500"），否则前端 Number 逻辑全部失效
        assertThat(json).doesNotContain("\"scoreTotal\":\"");

        java.util.regex.Matcher matcher = java.util.regex.Pattern
                .compile("\"scoreTotal\":(-?\\d+(?:\\.(\\d+))?)").matcher(json);
        assertThat(matcher.find()).as("响应中应存在 scoreTotal").isTrue();
        String fraction = matcher.group(2);
        assertThat(fraction == null ? 0 : fraction.length())
                .as("小数位应 ≤ 3（DECIMAL(6,3)）")
                .isLessThanOrEqualTo(3);
    }

    @Test
    @DisplayName("重复创建：409 40905")
    void duplicate_is40905() throws Exception {
        mockMvc.perform(post("/api/v1/matches")
                        .header("Authorization", bearer(OWNER))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body(1, 11, jobId)))
                .andExpect(status().isCreated());

        mockMvc.perform(post("/api/v1/matches")
                        .header("Authorization", bearer(OWNER))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body(1, 11, jobId)))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value(40905));
    }

    @Test
    @DisplayName("列表：只返回本人，分页包络齐全")
    void list_isIsolated() throws Exception {
        mockMvc.perform(post("/api/v1/matches")
                        .header("Authorization", bearer(OWNER))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body(1, 11, jobId)))
                .andExpect(status().isCreated());

        mockMvc.perform(get("/api/v1/matches").header("Authorization", bearer(OWNER)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.total").value(1))
                .andExpect(jsonPath("$.data.page").value(1))
                .andExpect(jsonPath("$.data.pageSize").value(20))
                .andExpect(jsonPath("$.data.totalPages").value(1));

        mockMvc.perform(get("/api/v1/matches").header("Authorization", bearer(OTHER)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.total").value(0))
                .andExpect(jsonPath("$.data.items", hasSize(0)));
    }

    // ------------------------------------------------------------------
    // 越权
    // ------------------------------------------------------------------

    @Test
    @DisplayName("越权读取他人报告：404 40406（不泄露存在性）")
    void detailOfOtherUser_is40406() throws Exception {
        String response = mockMvc.perform(post("/api/v1/matches")
                        .header("Authorization", bearer(OWNER))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body(1, 11, jobId)))
                .andExpect(status().isCreated())
                .andReturn().getResponse().getContentAsString();

        long id = ((Number) com.jayway.jsonpath.JsonPath.read(response, "$.data.id")).longValue();

        mockMvc.perform(get("/api/v1/matches/" + id).header("Authorization", bearer(OTHER)))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value(40406));
    }

    @Test
    @DisplayName("他人的职位：404 40405")
    void jobOfOtherUser_is40405() throws Exception {
        mockMvc.perform(post("/api/v1/matches")
                        .header("Authorization", bearer(OTHER))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body(1, 11, jobId)))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value(40405));
    }

    @Test
    @DisplayName("他人的简历版本：404 40404")
    void resumeVersionOfOtherUser_is40404() throws Exception {
        mockMvc.perform(post("/api/v1/matches")
                        .header("Authorization", bearer(OWNER))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body(1, 99, jobId)))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value(40404));
    }

    // ------------------------------------------------------------------
    // 夹具
    // ------------------------------------------------------------------

    @TestConfiguration(proxyBeanMethods = false)
    static class Fixture {

        @Bean
        public AuthProperties authProperties() {
            AuthProperties properties = new AuthProperties();
            properties.getJwt().setPrimaryKid(AuthTestFixtures.PRIMARY_KID);
            properties.getJwt().getKeys().put(
                    AuthTestFixtures.PRIMARY_KID, "ERERERERERERERERERERERERERERERERERERERERERE=");
            return properties;
        }

        @Bean
        public JwtKeyRegistry jwtKeyRegistry(AuthProperties properties) {
            return new JwtKeyRegistry(
                    properties.getJwt().getPrimaryKid(), properties.getJwt().getKeys());
        }

        @Bean
        public JwtCodec jwtCodec(JwtKeyRegistry registry, AuthProperties properties) {
            return new JwtCodec(registry, properties.getJwt().getIssuer(),
                    properties.getJwt().getAudience(), java.time.Clock.systemUTC());
        }

        @Bean
        public CurrentUserProvider currentUserProvider() {
            // "已装配"的 Provider：无令牌 → 401；未配置分支由 AuthUnconfiguredHttpTest 覆盖
            return new SecurityContextCurrentUserProvider(true);
        }

        @Bean
        public InMemoryJobRepository jobRepository() {
            return new InMemoryJobRepository();
        }

        @Bean
        public InMemoryJobMatchRepository jobMatchRepository() {
            return new InMemoryJobMatchRepository();
        }

        @Bean
        public InMemoryResumeRepository resumeRepository() {
            return new InMemoryResumeRepository();
        }

        @Bean
        public InMemoryResumeVersionRepository resumeVersionRepository() {
            return new InMemoryResumeVersionRepository();
        }

        /** E.14：展示名称装配（只读，不参与评分）。 */
        @Bean
        public com.jobpilot.match.service.MatchNamingService matchNamingService(
                InMemoryJobRepository jobRepository,
                InMemoryResumeVersionRepository resumeVersionRepository,
                InMemoryResumeRepository resumeRepository) {
            return new com.jobpilot.match.service.MatchNamingService(
                    jobRepository, resumeVersionRepository, resumeRepository);
        }

        @Bean
        public InMemoryResumeEvidenceSource resumeEvidenceSource() {
            return new InMemoryResumeEvidenceSource();
        }

        @Bean
        public RequirementExtractor requirementExtractor() {
            return new StubRequirementExtractor(List.of(
                    new StubRequirementExtractor.Spec("熟悉 Java 与 Spring Boot",
                            RequirementCategory.SKILL, RequirementLevel.REQUIRED,
                            List.of("java", "spring boot"), null, null),
                    new StubRequirementExtractor.Spec("5 年以上后端开发经验",
                            RequirementCategory.EXPERIENCE, RequirementLevel.REQUIRED,
                            List.of(), 5, null)));
        }

        @Bean
        public MatchWeights matchWeights() {
            return MatchWeights.mvpDefault();
        }

        @Bean
        public MatchingEngine matchingEngine(MatchWeights weights) {
            return new MatchingEngine(weights);
        }

        @Bean
        public MatchReportCodec matchReportCodec() {
            return new MatchReportCodec(JsonMapper.builder().build());
        }

        @Bean
        public MatchService matchService(
                JobRepository jobs,
                ResumeEvidenceSource evidence,
                RequirementExtractor extractor,
                JobMatchRepository matches,
                MatchingEngine engine,
                MatchReportCodec codec,
                MatchWeights weights) {
            return new MatchService(jobs, evidence, extractor, matches, engine, codec, weights);
        }

        /** 切片内不加载生产 Jackson 严格配置，补同型行为（未知字段拒绝）。 */
        @Bean
        public org.springframework.boot.jackson.autoconfigure.JsonMapperBuilderCustomizer
                failOnUnknownProperties() {
            return builder -> builder.enable(
                    tools.jackson.databind.DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES);
        }
    }
}
