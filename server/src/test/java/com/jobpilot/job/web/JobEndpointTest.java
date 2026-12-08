package com.jobpilot.job.web;

import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.nio.charset.StandardCharsets;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

import com.jobpilot.auth.config.AuthProperties;
import com.jobpilot.auth.identity.SecurityContextCurrentUserProvider;
import com.jobpilot.auth.token.JwtCodec;
import com.jobpilot.auth.token.JwtKeyRegistry;
import com.jobpilot.job.repository.InMemoryJobProvenanceRepository;
import com.jobpilot.job.repository.InMemoryJobRepository;
import com.jobpilot.job.service.JdExtractionService;
import com.jobpilot.job.service.JobService;
import com.jobpilot.user.service.CurrentUserProvider;

/**
 * 职位端点 HTTP 测试（E.3-B §八"HTTP 测试"）。
 *
 * <p>真实服务链：Controller → JobService → 内存替身仓储；认证用真实 JwtCodec 签发的
 * Bearer 令牌。数据库约束（唯一键/生成列）属 JDBC BLOCKED，不在此冒充。
 */
@WebMvcTest(
        controllers = JobController.class,
        properties = {
                "app.auth.jwt.primary-kid=k1",
                "app.auth.jwt.keys.k1=ERERERERERERERERERERERERERERERERERERERERERE="
        })
@Import(JobEndpointTest.Fixture.class)
class JobEndpointTest {

    static final long OWNER = 7L;

    static final long OTHER = 8L;

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private JwtCodec jwtCodec;

    @Autowired
    private InMemoryJobRepository jobs;

    @Autowired
    private InMemoryJobProvenanceRepository provenance;

    @MockitoBean
    private JdExtractionService jdExtractionService;

    @BeforeEach
    void reset() {
        jobs.clear();
        provenance.clear();
    }

    @TestConfiguration(proxyBeanMethods = false)
    static class Fixture {
        @Bean
        public AuthProperties authProperties() {
            AuthProperties properties = new AuthProperties();
            properties.getJwt().setPrimaryKid("k1");
            properties.getJwt().getKeys().put("k1",
                    "ERERERERERERERERERERERERERERERERERERERERERE=");
            return properties;
        }

        @Bean
        public JwtKeyRegistry jwtKeyRegistry(AuthProperties properties) {
            return new JwtKeyRegistry(properties.getJwt().getPrimaryKid(), properties.getJwt().getKeys());
        }

        @Bean
        public JwtCodec jwtCodec(JwtKeyRegistry registry, AuthProperties properties) {
            return new JwtCodec(registry, properties.getJwt().getIssuer(),
                    properties.getJwt().getAudience(), java.time.Clock.systemUTC());
        }

        @Bean
        public CurrentUserProvider currentUserProvider() {
            return new SecurityContextCurrentUserProvider(true);
        }

        @Bean
        public InMemoryJobRepository jobRepository() {
            return new InMemoryJobRepository();
        }

        @Bean
        public InMemoryJobProvenanceRepository jobProvenanceRepository() {
            return new InMemoryJobProvenanceRepository();
        }

        @Bean
        public JobService jobService(InMemoryJobRepository repository,
                InMemoryJobProvenanceRepository provenanceRepository) {
            return new JobService(repository, provenanceRepository);
        }

        /** 切片不加载生产 Jackson 严格配置，补同型行为（未知字段拒绝）。 */
        @Bean
        public org.springframework.boot.jackson.autoconfigure.JsonMapperBuilderCustomizer failOnUnknownProperties() {
            return builder -> builder.enable(
                    tools.jackson.databind.DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES);
        }
    }

    private String bearer(long userId) {
        return "Bearer " + jwtCodec.issue(userId);
    }

    private static final String CREATE_BODY = """
            {"title":"后端工程师","company":"某公司","location":"重庆",
             "jdText":"岗位职责：设计高并发服务","sourcePlatform":"manual",
             "sourceUrl":"https://example.com/jobs/1"}
            """;

    private long createJob(long userId) throws Exception {
        String response = mockMvc.perform(post("/api/v1/jobs")
                        .header("Authorization", bearer(userId))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(CREATE_BODY))
                .andExpect(status().isCreated())
                .andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8);
        return ((Number) com.jayway.jsonpath.JsonPath.read(response, "$.data.id")).longValue();
    }

    @Test
    @DisplayName("创建：201 + 持久化字段 + provenance（sourceType=user_edit）")
    void create_success() throws Exception {
        mockMvc.perform(post("/api/v1/jobs")
                        .header("Authorization", bearer(OWNER))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(CREATE_BODY))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.code").value(0))
                .andExpect(jsonPath("$.data.title").value("后端工程师"))
                .andExpect(jsonPath("$.data.company").value("某公司"))
                .andExpect(jsonPath("$.data.lifecycleStatus").value("active"))
                .andExpect(jsonPath("$.data.jdText").value("岗位职责：设计高并发服务"))
                .andExpect(jsonPath("$.data.provenance[?(@.field=='title')].sourceType")
                        .value(org.hamcrest.Matchers.hasItem("user_edit")))
                // 不暴露内部字段
                .andExpect(jsonPath("$.data.userId").doesNotExist())
                .andExpect(jsonPath("$.data.dedupeKey").doesNotExist());
    }

    @Test
    @DisplayName("未认证：401 40101（不匿名创建/读取）")
    void anonymous_isRejected() throws Exception {
        mockMvc.perform(post("/api/v1/jobs")
                        .contentType(MediaType.APPLICATION_JSON).content(CREATE_BODY))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value(40101));
        mockMvc.perform(get("/api/v1/jobs"))
                .andExpect(status().isUnauthorized());
    }

    @Test
    @DisplayName("校验：缺 title / 缺 jdText → 400 40001 + data.errors[]")
    void create_validation() throws Exception {
        mockMvc.perform(post("/api/v1/jobs")
                        .header("Authorization", bearer(OWNER))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"company\":\"某公司\"}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(40001))
                .andExpect(jsonPath("$.data.errors[*].field",
                        org.hamcrest.Matchers.hasItems("title", "jdText")));
    }

    @Test
    @DisplayName("去重：同用户重复添加 → 409 40904")
    void create_duplicate() throws Exception {
        createJob(OWNER);
        mockMvc.perform(post("/api/v1/jobs")
                        .header("Authorization", bearer(OWNER))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(CREATE_BODY))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value(40904));
    }

    @Test
    @DisplayName("列表：分页包络 items/page/pageSize/total/totalPages；只返回本人")
    void list_pagination() throws Exception {
        createJob(OWNER);

        mockMvc.perform(get("/api/v1/jobs?page=1&pageSize=1")
                        .header("Authorization", bearer(OWNER)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.items.length()").value(1))
                .andExpect(jsonPath("$.data.page").value(1))
                .andExpect(jsonPath("$.data.pageSize").value(1))
                .andExpect(jsonPath("$.data.total").value(1))
                .andExpect(jsonPath("$.data.totalPages").value(1));

        mockMvc.perform(get("/api/v1/jobs").header("Authorization", bearer(OTHER)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.total").value(0));
    }

    @Test
    @DisplayName("非法 sort / status → 400 40001")
    void list_invalidParams() throws Exception {
        mockMvc.perform(get("/api/v1/jobs?sort=jd_text,desc")
                        .header("Authorization", bearer(OWNER)))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(40001));
        mockMvc.perform(get("/api/v1/jobs?status=archived")
                        .header("Authorization", bearer(OWNER)))
                .andExpect(status().isBadRequest());
    }

    @Test
    @DisplayName("详情：本人 200；他人 404 40405（不泄露存在性）")
    void detail_isolation() throws Exception {
        long jobId = createJob(OWNER);

        mockMvc.perform(get("/api/v1/jobs/" + jobId).header("Authorization", bearer(OWNER)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.id").value(jobId));

        mockMvc.perform(get("/api/v1/jobs/" + jobId).header("Authorization", bearer(OTHER)))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value(40405));
    }

    @Test
    @DisplayName("更新：PUT 整体替换并可更新状态；请求体伪造 userId 被拒绝")
    void update_successAndForgedField() throws Exception {
        long jobId = createJob(OWNER);

        mockMvc.perform(put("/api/v1/jobs/" + jobId)
                        .header("Authorization", bearer(OWNER))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"title\":\"高级后端工程师\",\"company\":\"某公司\","
                                + "\"location\":\"成都\",\"jdText\":\"更新后的 JD\","
                                + "\"lifecycleStatus\":\"closed\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.title").value("高级后端工程师"))
                .andExpect(jsonPath("$.data.location").value("成都"))
                .andExpect(jsonPath("$.data.lifecycleStatus").value("closed"));

        mockMvc.perform(put("/api/v1/jobs/" + jobId)
                        .header("Authorization", bearer(OWNER))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"title\":\"x\",\"company\":\"y\",\"jdText\":\"z\",\"userId\":8}"))
                .andExpect(status().isBadRequest());
    }

    @Test
    @DisplayName("状态端点：合法值 200；非法值 400 40001；他人 404")
    void updateStatus() throws Exception {
        long jobId = createJob(OWNER);

        mockMvc.perform(put("/api/v1/jobs/" + jobId + "/status")
                        .header("Authorization", bearer(OWNER))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"status\":\"closed\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.lifecycleStatus").value("closed"));

        mockMvc.perform(put("/api/v1/jobs/" + jobId + "/status")
                        .header("Authorization", bearer(OWNER))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"status\":\"archived\"}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(40001));

        mockMvc.perform(put("/api/v1/jobs/" + jobId + "/status")
                        .header("Authorization", bearer(OTHER))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"status\":\"active\"}"))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value(40405));
    }

    // ------------------------------------------------------------------
    // JD 文件提取（MVP #4 文件上传）
    // ------------------------------------------------------------------

    @Test
    @DisplayName("JD 文件提取：200 返回文本与类型，不创建职位")
    void extractJdFile() throws Exception {
        byte[] content = "岗位职责：负责后端服务".getBytes(StandardCharsets.UTF_8);
        when(jdExtractionService.extract(OWNER, "jd.txt", content))
                .thenReturn(new JdExtractionService.JdText("岗位职责：负责后端服务", "txt"));

        mockMvc.perform(multipart("/api/v1/jobs/jd-extraction")
                        .file(new MockMultipartFile("file", "jd.txt", "text/plain", content))
                        .header("Authorization", bearer(OWNER)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.text").value("岗位职责：负责后端服务"))
                .andExpect(jsonPath("$.data.fileType").value("txt"));
    }

    @Test
    @DisplayName("JD 文件提取未登录：401")
    void extractJdFileRequiresAuth() throws Exception {
        mockMvc.perform(multipart("/api/v1/jobs/jd-extraction")
                        .file(new MockMultipartFile("file", "jd.txt", "text/plain",
                                "岗位职责".getBytes(StandardCharsets.UTF_8))))
                .andExpect(status().isUnauthorized());
    }
}
