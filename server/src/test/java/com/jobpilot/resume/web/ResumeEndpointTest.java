package com.jobpilot.resume.web;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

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
import org.springframework.test.web.servlet.MockMvc;

import com.jobpilot.auth.config.AuthProperties;
import com.jobpilot.auth.identity.SecurityContextCurrentUserProvider;
import com.jobpilot.auth.token.JwtCodec;
import com.jobpilot.auth.token.JwtKeyRegistry;
import com.jobpilot.resume.config.ResumeProperties;
import com.jobpilot.resume.domain.ResumeFileType;
import com.jobpilot.resume.parse.ExtractionResult;
import com.jobpilot.resume.parse.ResumeTextExtractor;
import com.jobpilot.resume.repository.InMemoryResumeRepository;
import com.jobpilot.resume.repository.InMemoryResumeStatsRepository;
import com.jobpilot.resume.repository.InMemoryResumeVersionRepository;
import com.jobpilot.resume.service.ResumeService;
import com.jobpilot.resume.service.ResumeUploadValidator;
import com.jobpilot.resume.storage.ResumeStorage;
import com.jobpilot.user.service.CurrentUserProvider;

/**
 * 简历端点 HTTP 测试（E.3-A §六"安全测试"与"集成测试"的应用层部分）。
 *
 * <p>真实服务链：Controller → ResumeService → 替身仓储/存储/解析器；
 * 认证使用真实 {@code JwtCodec} 签发的 Bearer 令牌（过滤器经生产配置条件装配）。
 * 数据库语义（JDBC）属 BLOCKED，不在本类冒充。
 */
@WebMvcTest(
        controllers = ResumeController.class,
        properties = {
                "app.auth.jwt.primary-kid=k1",
                "app.auth.jwt.keys.k1=ERERERERERERERERERERERERERERERERERERERERERE="
        })
@Import(ResumeEndpointTest.Fixture.class)
class ResumeEndpointTest {

    static final long OWNER = 7L;

    static final long OTHER = 8L;

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private JwtCodec jwtCodec;

    @Autowired
    private InMemoryResumeRepository resumes;

    @Autowired
    private InMemoryResumeVersionRepository versions;

    @Autowired
    private Fixture.StubExtractor extractor;

    /** 本切片使用的存储替身（E.8-A：用于断言实际写入的存储键，验证路径穿越不落到键上）。 */
    @Autowired
    private ResumeStorage storage;

    /** E.12：版本证据关联测试需要直接种入"事实 + 证据"，复用既有内存仓储。 */
    @Autowired
    private com.jobpilot.claim.repository.InMemoryClaimRepository claimRepo;

    @Autowired
    private com.jobpilot.claim.repository.InMemoryClaimEvidenceRepository evidence;

    @BeforeEach
    void reset() {
        resumes.clear();
        versions.clear();
        claimRepo.clear();
        evidence.clear();
        extractor.result = ExtractionResult.success("张三\n后端工程师\n六年经验");
    }

    @TestConfiguration(proxyBeanMethods = false)
    static class Fixture {

        @Bean
        public AuthProperties authProperties() {
            AuthProperties properties = new AuthProperties();
            properties.getJwt().setPrimaryKid("k1");
            properties.getJwt().getKeys().put(
                    "k1", "ERERERERERERERERERERERERERERERERERERERERERE=");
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
        public InMemoryResumeRepository resumeRepository() {
            return new InMemoryResumeRepository();
        }

        @Bean
        public InMemoryResumeVersionRepository resumeVersionRepository() {
            return new InMemoryResumeVersionRepository();
        }

        @Bean
        public StubExtractor stubExtractor() {
            return new StubExtractor();
        }

        @Bean
        public ResumeStorage resumeStorage() {
            return new NoopStorage();
        }

        @Bean
        public ResumeService resumeService(
                InMemoryResumeRepository resumeRepository,
                InMemoryResumeVersionRepository versionRepository,
                ResumeStorage storage,
                StubExtractor extractor,
                ResumeProperties properties) {
            return new ResumeService(resumeRepository, versionRepository, storage, extractor,
                    new ResumeUploadValidator(properties), properties);
        }

        @Bean
        public ResumeProperties resumeProperties() {
            return new ResumeProperties();
        }

        // ------------------------------------------------------------------
        // E.12：只读视图 + 版本证据关联所需的装配
        // ------------------------------------------------------------------

        @Bean
        public com.jobpilot.claim.repository.InMemoryClaimRepository claimRepository() {
            return new com.jobpilot.claim.repository.InMemoryClaimRepository();
        }

        @Bean
        public com.jobpilot.claim.repository.InMemoryClaimEvidenceRepository claimEvidenceRepository() {
            return new com.jobpilot.claim.repository.InMemoryClaimEvidenceRepository();
        }

        @Bean
        public com.jobpilot.claim.audit.InMemoryClaimAuditLog claimAuditLog() {
            return new com.jobpilot.claim.audit.InMemoryClaimAuditLog();
        }

        @Bean
        public com.jobpilot.claim.service.ClaimFamilyIdentityRegistry claimFamilyIdentityRegistry() {
            return new com.jobpilot.claim.service.ConfiguredClaimFamilyIdentityRegistry(List.of());
        }

        @Bean
        public java.time.Clock clock() {
            return java.time.Clock.systemUTC();
        }

        @Bean
        public com.jobpilot.claim.service.ClaimService claimService(
                com.jobpilot.claim.repository.InMemoryClaimRepository claimRepository,
                com.jobpilot.claim.repository.InMemoryClaimEvidenceRepository claimEvidenceRepository,
                com.jobpilot.claim.audit.InMemoryClaimAuditLog claimAuditLog,
                com.jobpilot.claim.service.ClaimFamilyIdentityRegistry claimFamilyIdentityRegistry,
                java.time.Clock clock) {
            return new com.jobpilot.claim.service.ClaimService(claimRepository, claimEvidenceRepository,
                    claimAuditLog, claimFamilyIdentityRegistry, clock);
        }

        @Bean
        public InMemoryResumeStatsRepository resumeStatsRepository(
                InMemoryResumeVersionRepository resumeVersionRepository,
                com.jobpilot.claim.repository.InMemoryClaimEvidenceRepository claimEvidenceRepository) {
            return new InMemoryResumeStatsRepository(resumeVersionRepository, claimEvidenceRepository);
        }

        @Bean
        public com.jobpilot.resume.service.ResumeOverviewService resumeOverviewService(
                ResumeService resumeService, InMemoryResumeStatsRepository resumeStatsRepository) {
            return new com.jobpilot.resume.service.ResumeOverviewService(
                    resumeService, resumeStatsRepository);
        }

        @Bean
        public com.jobpilot.resume.service.ResumeVersionClaimService resumeVersionClaimService(
                ResumeService resumeService,
                com.jobpilot.claim.service.ClaimService claimService) {
            return new com.jobpilot.resume.service.ResumeVersionClaimService(resumeService, claimService);
        }

        /** 切片内不加载生产 Jackson 严格配置，补同型行为（未知字段拒绝）。 */
        @Bean
        public org.springframework.boot.jackson.autoconfigure.JsonMapperBuilderCustomizer failOnUnknownProperties() {
            return builder -> builder.enable(
                    tools.jackson.databind.DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES);
        }

        static class StubExtractor implements ResumeTextExtractor {
            ExtractionResult result = ExtractionResult.success("默认文本");

            @Override
            public ExtractionResult extract(long userId, byte[] content, ResumeFileType type) {
                return result;
            }
        }

        static class NoopStorage implements ResumeStorage {
            private final List<String> stored = new ArrayList<>();

            /** 供断言：本切片内实际写入的存储键（E.8-A）。 */
            List<String> stored() {
                return List.copyOf(stored);
            }

            @Override
            public String store(long userId, ResumeFileType type, byte[] content) {
                String key = "users/" + userId + "/" + UUID.randomUUID() + "." + type.extension();
                stored.add(key);
                return key;
            }

            @Override
            public void delete(String key) {
                stored.remove(key);
            }

            @Override
            public byte[] load(String key) {
                throw new UnsupportedOperationException();
            }
        }
    }

    private static long readLong(String json, String path) {
        Object value = com.jayway.jsonpath.JsonPath.read(json, path);
        return ((Number) value).longValue();
    }

    private String bearer(long userId) {
        return "Bearer " + jwtCodec.issue(userId);
    }

    static byte[] docxBytes() {
        ByteArrayOutputStream buffer = new ByteArrayOutputStream();
        try (ZipOutputStream zip = new ZipOutputStream(buffer)) {
            zip.putNextEntry(new ZipEntry("[Content_Types].xml"));
            zip.write("<Types/>".getBytes(StandardCharsets.UTF_8));
            zip.closeEntry();
            zip.putNextEntry(new ZipEntry("word/document.xml"));
            zip.write("<w:document/>".getBytes(StandardCharsets.UTF_8));
            zip.closeEntry();
        } catch (Exception ex) {
            throw new IllegalStateException(ex);
        }
        return buffer.toByteArray();
    }

    private MockMultipartFile docxFile() {
        return new MockMultipartFile("file", "我的简历.docx",
                "application/octet-stream", docxBytes());
    }

    // ------------------------------------------------------------------
    // 上传
    // ------------------------------------------------------------------

    @Test
    @DisplayName("路径穿越文件名：../../etc/passwd.docx 仍落在 users/{uid}/ 下，存储键不含 .. 或 etc")
    void upload_traversalFilename_doesNotReachStorageKey() throws Exception {
        MockMultipartFile evil = new MockMultipartFile("file", "../../etc/passwd.docx",
                "application/octet-stream", docxBytes());

        int before = ((ResumeEndpointTest.Fixture.NoopStorage) storage).stored().size();

        mockMvc.perform(multipart("/api/v1/resumes").file(evil)
                        .header("Authorization", bearer(OWNER)))
                .andExpect(status().isCreated());

        List<String> keys = ((ResumeEndpointTest.Fixture.NoopStorage) storage).stored();
        assertThat(keys).as("本次上传恰好新增一个存储键").hasSize(before + 1);
        assertThat(keys.get(keys.size() - 1))
                .as("存储键只能由服务端生成：users/{uid}/{uuid}.{ext}")
                .startsWith("users/" + OWNER + "/")
                .doesNotContain("..")
                .doesNotContain("etc");
    }

    @Test
    @DisplayName("上传 DOCX → 201，返回解析文本与 parse 版本")
    void upload_returnsParsedContent() throws Exception {
        mockMvc.perform(multipart("/api/v1/resumes").file(docxFile())
                        .header("Authorization", bearer(OWNER)))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.code").value(0))
                .andExpect(jsonPath("$.data.title").value("我的简历"))
                .andExpect(jsonPath("$.data.parseStatus").value("succeeded"))
                .andExpect(jsonPath("$.data.currentVersion.versionNo").value(1))
                .andExpect(jsonPath("$.data.currentVersion.source").value("parse"))
                .andExpect(jsonPath("$.data.currentVersion.content").value("张三\n后端工程师\n六年经验"));
    }

    @Test
    @DisplayName("解析失败 → 201 + parseStatus=failed + currentVersion=null（不伪造解析结果）")
    void upload_parseFailure_isExplicit() throws Exception {
        extractor.result = ExtractionResult.failure("empty_text");

        mockMvc.perform(multipart("/api/v1/resumes").file(docxFile())
                        .header("Authorization", bearer(OWNER)))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.data.parseStatus").value("failed"))
                .andExpect(jsonPath("$.data.currentVersion").doesNotExist());
    }

    @Test
    @DisplayName("空文件 → 400 40001；错误扩展名 → 415 41501")
    void upload_invalidFiles() throws Exception {
        MockMultipartFile empty = new MockMultipartFile("file", "a.docx",
                "application/octet-stream", new byte[0]);
        mockMvc.perform(multipart("/api/v1/resumes").file(empty)
                        .header("Authorization", bearer(OWNER)))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(40001));

        MockMultipartFile rtf = new MockMultipartFile("file", "a.rtf",
                "application/octet-stream", docxBytes());
        mockMvc.perform(multipart("/api/v1/resumes").file(rtf)
                        .header("Authorization", bearer(OWNER)))
                .andExpect(status().isUnsupportedMediaType())
                .andExpect(jsonPath("$.code").value(41501));
    }

    @Test
    @DisplayName("未认证不能上传（401 40101）")
    void upload_anonymous_isRejected() throws Exception {
        mockMvc.perform(multipart("/api/v1/resumes").file(docxFile()))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value(40101));
    }

    // ------------------------------------------------------------------
    // 查询与隔离
    // ------------------------------------------------------------------

    @Test
    @DisplayName("列表只返回自己的简历（他人简历不可见）")
    void list_isIsolated() throws Exception {
        mockMvc.perform(multipart("/api/v1/resumes").file(docxFile())
                .header("Authorization", bearer(OWNER))).andExpect(status().isCreated());

        mockMvc.perform(get("/api/v1/resumes").header("Authorization", bearer(OWNER)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.length()").value(1))
                .andExpect(jsonPath("$.data[0].title").value("我的简历"));

        mockMvc.perform(get("/api/v1/resumes").header("Authorization", bearer(OTHER)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.length()").value(0));
    }

    @Test
    @DisplayName("用户 A 不能读取用户 B 的简历（404 40403，不泄露存在性）")
    void detail_otherUsersResume_is404() throws Exception {
        String response = mockMvc.perform(multipart("/api/v1/resumes").file(docxFile())
                        .header("Authorization", bearer(OWNER)))
                .andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8);
        long resumeId = readLong(response, "$.data.id");

        mockMvc.perform(get("/api/v1/resumes/" + resumeId)
                        .header("Authorization", bearer(OTHER)))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value(40403));
    }

    // ------------------------------------------------------------------
    // 人工编辑
    // ------------------------------------------------------------------

    @Test
    @DisplayName("人工编辑 → 200 新版本（versionNo=2 / source=user_edit）；版本列表保留 parse 版本")
    void editContent_appendsVersion() throws Exception {
        String response = mockMvc.perform(multipart("/api/v1/resumes").file(docxFile())
                        .header("Authorization", bearer(OWNER)))
                .andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8);
        long resumeId = readLong(response, "$.data.id");
        long versionId = readLong(response, "$.data.currentVersion.id");

        mockMvc.perform(put("/api/v1/resumes/" + resumeId + "/versions/" + versionId + "/content")
                        .header("Authorization", bearer(OWNER))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"content\":\"人工修改后的文本\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.versionNo").value(2))
                .andExpect(jsonPath("$.data.source").value("user_edit"))
                .andExpect(jsonPath("$.data.content").value("人工修改后的文本"));

        mockMvc.perform(get("/api/v1/resumes/" + resumeId + "/versions")
                        .header("Authorization", bearer(OWNER)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.length()").value(2))
                .andExpect(jsonPath("$.data[0].source").value("parse"))
                .andExpect(jsonPath("$.data[1].source").value("user_edit"));
    }

    @Test
    @DisplayName("人工编辑：不能改他人版本（404 40403）；请求体伪造 userId 被拒绝（400）")
    void editContent_isolationAndForgedFields() throws Exception {
        String response = mockMvc.perform(multipart("/api/v1/resumes").file(docxFile())
                        .header("Authorization", bearer(OWNER)))
                .andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8);
        long resumeId = readLong(response, "$.data.id");
        long versionId = readLong(response, "$.data.currentVersion.id");

        mockMvc.perform(put("/api/v1/resumes/" + resumeId + "/versions/" + versionId + "/content")
                        .header("Authorization", bearer(OTHER))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"content\":\"越权修改\"}"))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value(40403));

        mockMvc.perform(put("/api/v1/resumes/" + resumeId + "/versions/" + versionId + "/content")
                        .header("Authorization", bearer(OWNER))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"content\":\"正常\",\"userId\":8}"))
                .andExpect(status().isBadRequest());
    }

    // ------------------------------------------------------------------
    // E.12：只读视图（版本数/最近版本/证据统计）与版本证据关联
    // ------------------------------------------------------------------

    @Test
    @DisplayName("E12-1 列表：返回真实的版本数与最近版本信息（无版本时 latestVersionNo=null，不伪造 0）")
    void list_carriesVersionStats() throws Exception {
        String response = mockMvc.perform(multipart("/api/v1/resumes").file(docxFile())
                        .header("Authorization", bearer(OWNER)))
                .andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8);
        long resumeId = readLong(response, "$.data.id");

        mockMvc.perform(get("/api/v1/resumes").header("Authorization", bearer(OWNER)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.length()").value(1))
                .andExpect(jsonPath("$.data[0].versionCount").value(1))
                .andExpect(jsonPath("$.data[0].latestVersionNo").value(1))
                // 最近版本时间来自 resume_versions.created_at（不是 resumes.created_at）
                .andExpect(jsonPath("$.data[0].lastVersionAt").isNotEmpty());

        // 无版本的简历（解析失败）：直接种入，验证统计如实为 0 / null，
        // 而不是把 resumes.created_at 冒充成"最近版本时间"
        long emptyResumeId = resumes.insert(new com.jobpilot.resume.repository.ResumeRepository.NewResume(
                OWNER, "解析失败的简历", "users/7/failed.docx",
                com.jobpilot.resume.domain.ResumeFileType.DOCX,
                "b".repeat(64), com.jobpilot.resume.domain.ResumeParseStatus.FAILED)).id();

        mockMvc.perform(get("/api/v1/resumes/" + emptyResumeId).header("Authorization", bearer(OWNER)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.versionCount").value(0))
                .andExpect(jsonPath("$.data.latestVersionNo")
                        .value(org.hamcrest.Matchers.nullValue()))
                .andExpect(jsonPath("$.data.lastVersionAt")
                        .value(org.hamcrest.Matchers.nullValue()));
    }

    @Test
    @DisplayName("E12-3 版本列表：current 由服务端当前版本指针决定，证据统计来自真实证据行")
    void versions_carryCurrentFlagAndEvidenceCounts() throws Exception {
        String response = mockMvc.perform(multipart("/api/v1/resumes").file(docxFile())
                        .header("Authorization", bearer(OWNER)))
                .andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8);
        long resumeId = readLong(response, "$.data.id");
        long v1 = readLong(response, "$.data.currentVersion.id");

        // 给 v1 种一条事实 + 两条证据（同一事实两条证据：证据数 2、事实数 1）
        seedAnchoredClaim(OWNER, v1, "六年 Java 后端经验", "cf_e12_001", 1);
        seedEvidence(OWNER, v1, "ev_e12_001b", "cf_e12_001", "六年 Java 后端经验", 1);

        mockMvc.perform(get("/api/v1/resumes/" + resumeId + "/versions")
                        .header("Authorization", bearer(OWNER)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.length()").value(1))
                .andExpect(jsonPath("$.data[0].current").value(true))
                .andExpect(jsonPath("$.data[0].fileType").value("docx"))
                .andExpect(jsonPath("$.data[0].evidenceCount").value(2))
                .andExpect(jsonPath("$.data[0].claimCount").value(1));

        // 编辑追加 v2：v2 成为当前版本，v1 不再是 —— current 不由版本号推断，但两者一致
        mockMvc.perform(put("/api/v1/resumes/" + resumeId + "/versions/" + v1 + "/content")
                        .header("Authorization", bearer(OWNER))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"content\":\"编辑后的文本\"}"))
                .andExpect(status().isOk());

        mockMvc.perform(get("/api/v1/resumes/" + resumeId + "/versions")
                        .header("Authorization", bearer(OWNER)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.length()").value(2))
                .andExpect(jsonPath("$.data[0].versionNo").value(1))
                .andExpect(jsonPath("$.data[0].current").value(false))
                .andExpect(jsonPath("$.data[1].versionNo").value(2))
                .andExpect(jsonPath("$.data[1].current").value(true))
                // 新版本没有任何证据：0 而不是继承旧版本的统计
                .andExpect(jsonPath("$.data[1].evidenceCount").value(0))
                .andExpect(jsonPath("$.data[1].claimCount").value(0));
    }

    @Test
    @DisplayName("E12-5 版本证据：返回该版本锚定的事实与证据，定位四要素与 resumeVersionId 正确")
    void versionClaims_returnsAnchoredFacts() throws Exception {
        String response = mockMvc.perform(multipart("/api/v1/resumes").file(docxFile())
                        .header("Authorization", bearer(OWNER)))
                .andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8);
        long resumeId = readLong(response, "$.data.id");
        long v1 = readLong(response, "$.data.currentVersion.id");

        seedAnchoredClaim(OWNER, v1, "六年 Java 后端经验", "cf_e12_002", 1);

        mockMvc.perform(get("/api/v1/resumes/" + resumeId + "/versions/" + v1 + "/claims")
                        .header("Authorization", bearer(OWNER)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.length()").value(1))
                .andExpect(jsonPath("$.data[0].claimFamilyId").value("cf_e12_002"))
                .andExpect(jsonPath("$.data[0].verificationStatus").value("verified"))
                .andExpect(jsonPath("$.data[0].pendingIdentity").value(false))
                .andExpect(jsonPath("$.data[0].evidence.length()").value(1))
                .andExpect(jsonPath("$.data[0].evidence[0].resumeVersionId").value(v1))
                .andExpect(jsonPath("$.data[0].evidence[0].evidenceType").value("resume_excerpt"))
                .andExpect(jsonPath("$.data[0].evidence[0].locator.paragraph").value(1))
                .andExpect(jsonPath("$.data[0].evidence[0].locator.charStart").value(0))
                .andExpect(jsonPath("$.data[0].evidence[0].locator.charEnd").value(12))
                .andExpect(jsonPath("$.data[0].evidence[0].locatorComplete").value(true));
    }

    @Test
    @DisplayName("E12-5 版本证据：paragraph 显式为 null 仍合法（E.9-R2），不折算成 0/1，不标记为完整")
    void versionClaims_paragraphNullIsLegalNotComplete() throws Exception {
        String response = mockMvc.perform(multipart("/api/v1/resumes").file(docxFile())
                        .header("Authorization", bearer(OWNER)))
                .andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8);
        long resumeId = readLong(response, "$.data.id");
        long v1 = readLong(response, "$.data.currentVersion.id");

        // paragraph = null（已知无法确定段落），char 区间仍然真实
        evidence.insert(new com.jobpilot.claim.repository.ClaimEvidenceRepository.NewEvidence(
                OWNER, "cl_e12_null_1", "cf_e12_null", v1, "ev_e12_null",
                com.jobpilot.claim.domain.EvidenceType.RESUME_EXCERPT, "六年 Java 后端经验",
                new com.jobpilot.claim.domain.ClaimLocator(null, null, 0, 12),
                null, null, null, null, null, null,
                com.jobpilot.claim.domain.ClaimIds.sha256Hex("六年 Java 后端经验")));
        claimRepo.seed(new com.jobpilot.claim.domain.Claim(
                9001L, OWNER, "cf_e12_null", "cl_e12_null_1", 1,
                com.jobpilot.claim.domain.ClaimType.SKILL, "六年 Java 后端经验",
                com.jobpilot.claim.domain.ClaimIds.sha256Hex("六年 Java 后端经验"),
                com.jobpilot.claim.domain.ClaimSourceType.RESUME_PARSED,
                com.jobpilot.claim.domain.ClaimVerificationStatus.VERIFIED,
                null, null, java.time.Instant.now(), java.time.Instant.now(), null));

        mockMvc.perform(get("/api/v1/resumes/" + resumeId + "/versions/" + v1 + "/claims")
                        .header("Authorization", bearer(OWNER)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.length()").value(1))
                // 显式 null：键存在、值为 null，不折算成 0 或 1
                .andExpect(jsonPath("$.data[0].evidence[0].locator.paragraph")
                        .value(org.hamcrest.Matchers.nullValue()))
                .andExpect(jsonPath("$.data[0].evidence[0].locator.charStart").value(0))
                .andExpect(jsonPath("$.data[0].evidence[0].locator.charEnd").value(12))
                .andExpect(jsonPath("$.data[0].evidence[0].locatorComplete").value(false));
    }

    @Test
    @DisplayName("E12-5 版本证据：跨用户访问一律 404（未认证 401），不泄露他人版本是否存在")
    void versionClaims_isolation() throws Exception {
        String response = mockMvc.perform(multipart("/api/v1/resumes").file(docxFile())
                        .header("Authorization", bearer(OWNER)))
                .andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8);
        long resumeId = readLong(response, "$.data.id");
        long v1 = readLong(response, "$.data.currentVersion.id");
        seedAnchoredClaim(OWNER, v1, "六年 Java 后端经验", "cf_e12_003", 1);

        mockMvc.perform(get("/api/v1/resumes/" + resumeId + "/versions/" + v1 + "/claims")
                        .header("Authorization", bearer(OTHER)))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value(40403));

        mockMvc.perform(get("/api/v1/resumes/" + resumeId + "/versions/" + v1 + "/claims"))
                .andExpect(status().isUnauthorized());

        // 版本不属于该简历 → 40404（三元组校验，而不是"有版本 id 就读得到"）
        mockMvc.perform(get("/api/v1/resumes/" + (resumeId + 1) + "/versions/" + v1 + "/claims")
                        .header("Authorization", bearer(OWNER)))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value(40403));
    }

    // ------------------------------------------------------------------
    // E.12 辅助：种入"事实 + 简历版本证据"
    // ------------------------------------------------------------------

    private void seedAnchoredClaim(long userId, long versionId, String text, String family, int paragraph) {
        String claimId = com.jobpilot.claim.domain.ClaimIds.claimId(family, 1);
        claimRepo.seed(new com.jobpilot.claim.domain.Claim(
                8000L + Math.abs(claimId.hashCode() % 1000), userId, family, claimId, 1,
                com.jobpilot.claim.domain.ClaimType.SKILL, text,
                com.jobpilot.claim.domain.ClaimIds.sha256Hex(text),
                com.jobpilot.claim.domain.ClaimSourceType.RESUME_PARSED,
                com.jobpilot.claim.domain.ClaimVerificationStatus.VERIFIED,
                null, null, java.time.Instant.now(), java.time.Instant.now(), null));
        seedEvidence(userId, versionId, "ev_" + claimId, family, text, paragraph);
    }

    private void seedEvidence(long userId, long versionId, String evidenceId, String family,
            String text, int paragraph) {
        evidence.insert(new com.jobpilot.claim.repository.ClaimEvidenceRepository.NewEvidence(
                userId, com.jobpilot.claim.domain.ClaimIds.claimId(family, 1), family, versionId,
                evidenceId, com.jobpilot.claim.domain.EvidenceType.RESUME_EXCERPT, text,
                new com.jobpilot.claim.domain.ClaimLocator(1, paragraph, 0, text.length()),
                null, null, null, null, null, null,
                com.jobpilot.claim.domain.ClaimIds.sha256Hex(text)));
    }
}
