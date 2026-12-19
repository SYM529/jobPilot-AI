package com.jobpilot.auth.web;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;

import com.jobpilot.auth.config.AuthProperties;
import com.jobpilot.auth.identity.SecurityContextCurrentUserProvider;
import com.jobpilot.auth.password.Argon2PasswordHasher;
import com.jobpilot.auth.password.PasswordHasher;
import com.jobpilot.job.service.JdExtractionService;
import com.jobpilot.resume.config.ResumeProperties;
import com.jobpilot.resume.parse.DisabledResumeTextExtractor;
import com.jobpilot.resume.service.ResumeUploadValidator;
import com.jobpilot.user.repository.InMemoryUserRepository;
import com.jobpilot.user.repository.UserRepository;
import com.jobpilot.user.service.CurrentUserProvider;
import com.jobpilot.user.service.UserRegistrationService;
import com.jobpilot.user.web.MeController;
import com.jobpilot.user.web.UserController;

/**
 * 认证未配置时的 HTTP 行为验证（E.2-C5 §2）。
 *
 * <p><b>场景</b>：不设置 {@code app.auth.jwt.primary-kid} 的 MVC 切片——
 * 生产装配下 {@code JwtCodec / AuthService / SessionService} 均不存在。
 *
 * <p><b>契约要求</b>（E.2-C1 端点契约 §2/§3/§4/§5 失败表）：认证不可用 ⇒
 * <b>503 50301</b>。<b>404 不是合法答案</b>——E.2-C4 曾让 AuthController 随密钥缺失
 * 整体不注册，导致 404 冒充 503，本测试类就是这一契约退化的回归守卫
 * （修复：路由恒在 + {@code ObjectProvider} 解析失败 ⇒ 503）。
 *
 * <p>同时验证认证未配置<b>不影响</b>：A-1 注册独立可用（公开、不依赖签名密钥）、
 * A-6 匿名访问仍被拒绝（fail-closed，绝不匿名放行）。
 */
@WebMvcTest(controllers = {
        AuthController.class, MeController.class, UserController.class,
        com.jobpilot.user.web.UserProfileController.class,
        com.jobpilot.resume.web.ResumeController.class,
        com.jobpilot.job.web.JobController.class,
        com.jobpilot.match.web.MatchController.class,
        com.jobpilot.claim.web.ClaimController.class})
@Import(AuthUnconfiguredHttpTest.UnconfiguredFixture.class)
class AuthUnconfiguredHttpTest {

    @Autowired
    private MockMvc mockMvc;

    /**
     * 认证未配置的最小装配：只有注册链路与"未就绪"身份源。
     * <b>刻意不提供</b> AuthService / SessionService / JwtCodec / 密钥属性——
     * 这正是"不创建虚假 AuthService、不放宽密钥配置要求"的测试级表达。
     */
    @TestConfiguration(proxyBeanMethods = false)
    static class UnconfiguredFixture {

        @Bean
        public UserRepository userRepository() {
            return new InMemoryUserRepository();
        }

        @Bean
        public PasswordHasher passwordHasher() {
            return new Argon2PasswordHasher();
        }

        @Bean
        public UserRegistrationService userRegistrationService(
                UserRepository userRepository, PasswordHasher passwordHasher) {
            return new UserRegistrationService(userRepository, passwordHasher);
        }

        @Bean
        public AuthProperties authProperties() {
            // 默认构造 = cookie Secure 最安全值；无任何 JWT 密钥字段被填充
            return new AuthProperties();
        }

        @Bean
        public com.jobpilot.auth.login.LoginAttemptLimiter loginAttemptLimiter() {
            // 认证未装配时请求在限流前即 503，这里只需满足控制器依赖
            return new com.jobpilot.auth.login.InMemoryLoginAttemptLimiter();
        }

        @Bean
        public JdExtractionService jdExtractionService() {
            // 本类只验证认证未配置时的 503；文件提取不会被调用，用禁用解析器占位。
            return new JdExtractionService(
                    new ResumeUploadValidator(new ResumeProperties()),
                    new DisabledResumeTextExtractor());
        }

        @Bean
        public com.jobpilot.job.service.JdUrlImportService jdUrlImportService() {
            // 本类只验证认证未配置时的 503；链接导入不会被调用，满足控制器依赖即可。
            return new com.jobpilot.job.service.JdUrlImportService();
        }

        @Bean
        public CurrentUserProvider currentUserProvider() {
            // "认证能力未装配"的生产同型 Provider：requireCurrentUserId → 503
            return new SecurityContextCurrentUserProvider(false);
        }

        @Bean
        public com.jobpilot.user.repository.UserProfileRepository userProfileRepository() {
            return new com.jobpilot.user.repository.InMemoryUserProfileRepository();
        }

        @Bean
        public com.jobpilot.user.service.UserProfileService userProfileService(
                CurrentUserProvider provider,
                com.jobpilot.user.repository.UserProfileRepository repository) {
            return new com.jobpilot.user.service.UserProfileService(provider, repository);
        }

        // E.3-A：简历端点同样恒注册、认证未配置时 fail-closed 503（绝不匿名上传/读取）
        @Bean
        public com.jobpilot.resume.repository.ResumeRepository resumeRepository() {
            return new com.jobpilot.resume.repository.InMemoryResumeRepository();
        }

        @Bean
        public com.jobpilot.resume.repository.ResumeVersionRepository resumeVersionRepository() {
            return new com.jobpilot.resume.repository.InMemoryResumeVersionRepository();
        }

        @Bean
        public com.jobpilot.resume.storage.ResumeStorage resumeStorage() {
            return new com.jobpilot.resume.storage.ResumeStorage() {
                @Override
                public String store(long userId, com.jobpilot.resume.domain.ResumeFileType type, byte[] content) {
                    return "users/" + userId + "/stub." + type.extension();
                }

                @Override
                public void delete(String key) {
                    // no-op
                }

                @Override
                public byte[] load(String key) {
                    throw new UnsupportedOperationException();
                }
            };
        }

        @Bean
        public com.jobpilot.resume.parse.ResumeTextExtractor resumeTextExtractor() {
            return (userId, content, type) ->
                    com.jobpilot.resume.parse.ExtractionResult.failure("extractor_disabled");
        }

        @Bean
        public com.jobpilot.resume.config.ResumeProperties resumeProperties() {
            return new com.jobpilot.resume.config.ResumeProperties();
        }

        @Bean
        public com.jobpilot.resume.service.ResumeService resumeService(
                com.jobpilot.resume.repository.ResumeRepository resumeRepository,
                com.jobpilot.resume.repository.ResumeVersionRepository versionRepository,
                com.jobpilot.resume.storage.ResumeStorage resumeStorage,
                com.jobpilot.resume.parse.ResumeTextExtractor resumeTextExtractor,
                com.jobpilot.resume.config.ResumeProperties resumeProperties) {
            return new com.jobpilot.resume.service.ResumeService(
                    resumeRepository, versionRepository, resumeStorage, resumeTextExtractor,
                    new com.jobpilot.resume.service.ResumeUploadValidator(resumeProperties),
                    resumeProperties);
        }

        /**
         * E.12：只读统计端口。本上下文只验证"未认证请求在守卫层就被 503 拒绝"，
         * 永远不会走到统计查询，因此返回空 Map 即可（不连库、不伪造数字）。
         */
        @Bean
        public com.jobpilot.resume.repository.ResumeStatsRepository resumeStatsRepository() {
            return new com.jobpilot.resume.repository.ResumeStatsRepository() {
                @Override
                public java.util.Map<Long, VersionStats> versionStatsByResume(
                        long userId, java.util.Collection<Long> resumeIds) {
                    return java.util.Map.of();
                }

                @Override
                public java.util.Map<Long, EvidenceStats> evidenceStatsByVersion(
                        long userId, java.util.Collection<Long> versionIds) {
                    return java.util.Map.of();
                }
            };
        }

        @Bean
        public com.jobpilot.resume.service.ResumeOverviewService resumeOverviewService(
                com.jobpilot.resume.service.ResumeService resumeService,
                com.jobpilot.resume.repository.ResumeStatsRepository resumeStatsRepository) {
            return new com.jobpilot.resume.service.ResumeOverviewService(
                    resumeService, resumeStatsRepository);
        }

        @Bean
        public com.jobpilot.resume.service.ResumeVersionClaimService resumeVersionClaimService(
                com.jobpilot.resume.service.ResumeService resumeService,
                com.jobpilot.claim.service.ClaimService claimService) {
            return new com.jobpilot.resume.service.ResumeVersionClaimService(resumeService, claimService);
        }

        // E.3-B：职位端点同样恒注册、认证未配置时 fail-closed 503
        @Bean
        public com.jobpilot.job.repository.JobRepository jobRepository() {
            return new com.jobpilot.job.repository.InMemoryJobRepository();
        }

        @Bean
        public com.jobpilot.job.repository.JobProvenanceRepository jobProvenanceRepository() {
            return new com.jobpilot.job.repository.InMemoryJobProvenanceRepository();
        }

        @Bean
        public com.jobpilot.job.service.JobService jobService(
                com.jobpilot.job.repository.JobRepository jobRepository,
                com.jobpilot.job.repository.JobProvenanceRepository jobProvenanceRepository) {
            return new com.jobpilot.job.service.JobService(jobRepository, jobProvenanceRepository);
        }

        /** E.14：匹配结果的展示名称装配（本上下文在守卫层即 503，不会走到查询）。 */
        @Bean
        public com.jobpilot.match.service.MatchNamingService matchNamingService(
                com.jobpilot.job.repository.JobRepository jobRepository,
                com.jobpilot.resume.repository.ResumeVersionRepository resumeVersionRepository,
                com.jobpilot.resume.repository.ResumeRepository resumeRepository) {
            return new com.jobpilot.match.service.MatchNamingService(
                    jobRepository, resumeVersionRepository, resumeRepository);
        }

        // E.4-A：匹配服务（提取器为 fail-closed 的 disabled 实现；
        // 本上下文只验证"未认证请求在守卫层就被 503 拒绝"，不会走到提取）
        @Bean
        public com.jobpilot.claim.service.ClaimService claimService() {
            return new com.jobpilot.claim.service.ClaimService(
                    new com.jobpilot.claim.repository.InMemoryClaimRepository(),
                    new com.jobpilot.claim.repository.InMemoryClaimEvidenceRepository(),
                    new com.jobpilot.claim.audit.InMemoryClaimAuditLog(),
                    new com.jobpilot.claim.service.ConfiguredClaimFamilyIdentityRegistry(java.util.List.of()),
                    java.time.Clock.systemUTC());
        }

        @Bean
        public com.jobpilot.match.service.MatchService matchService(
                com.jobpilot.job.repository.JobRepository jobRepository,
                com.jobpilot.job.repository.JobProvenanceRepository provenanceRepository) {
            com.jobpilot.match.domain.MatchWeights weights =
                    com.jobpilot.match.domain.MatchWeights.mvpDefault();
            return new com.jobpilot.match.service.MatchService(
                    jobRepository,
                    new com.jobpilot.match.fact.InMemoryResumeEvidenceSource(),
                    com.jobpilot.match.parse.RequirementExtractor.disabled(),
                    new com.jobpilot.match.repository.InMemoryJobMatchRepository(),
                    new com.jobpilot.match.engine.MatchingEngine(weights),
                    new com.jobpilot.match.service.MatchReportCodec(
                            tools.jackson.databind.json.JsonMapper.builder().build()),
                    weights);
        }
    }

    // ------------------------------------------------------------------
    // §2.1 应用可启动：能到达本测试即证明（@WebMvcTest 上下文未失败）
    // ------------------------------------------------------------------

    @Test
    @DisplayName("§2.2 A-2 登录：认证未配置 → 503 50301，而不是路由未注册的 404")
    void login_withoutAuthConfig_is503not404() throws Exception {
        mockMvc.perform(post("/api/v1/auth/sessions")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"email\":\"user@example.com\",\"password\":\"correct-horse-battery-42\"}"))
                .andExpect(status().isServiceUnavailable())
                .andExpect(jsonPath("$.code").value(50301));
    }

    @Test
    @DisplayName("§2.3 A-3 轮换：无 CSRF 头 → 403 40301（请求校验优先）；带头 → 503 50301")
    void rotate_withoutAuthConfig_is503not404() throws Exception {
        mockMvc.perform(post("/api/v1/auth/sessions/rotations"))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value(40301));

        mockMvc.perform(post("/api/v1/auth/sessions/rotations")
                        .header(RefreshCookieWriter.CSRF_HEADER, RefreshCookieWriter.CSRF_HEADER_VALUE))
                .andExpect(status().isServiceUnavailable())
                .andExpect(jsonPath("$.code").value(50301));
    }

    @Test
    @DisplayName("§2.4 A-4 登出当前设备：认证未配置 → 503 50301")
    void logoutCurrent_withoutAuthConfig_is503not404() throws Exception {
        mockMvc.perform(delete("/api/v1/auth/sessions/current"))
                .andExpect(status().isServiceUnavailable())
                .andExpect(jsonPath("$.code").value(50301));
    }

    @Test
    @DisplayName("§2.5 A-5 登出全部设备：认证未配置 → 503 50301（守卫 Provider 未就绪分支）")
    void logoutAll_withoutAuthConfig_is503not404() throws Exception {
        mockMvc.perform(delete("/api/v1/auth/sessions"))
                .andExpect(status().isServiceUnavailable())
                .andExpect(jsonPath("$.code").value(50301));
    }

    @Test
    @DisplayName("§2.6 A-1 注册：认证未配置时独立可用 → 201（公开端点，不依赖签名密钥）")
    void register_withoutAuthConfig_stillWorks() throws Exception {
        mockMvc.perform(post("/api/v1/users")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"email\":\"new-user@example.com\","
                                + "\"password\":\"correct-horse-battery-42\","
                                + "\"displayName\":\"新用户\"}"))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.code").value(0))
                .andExpect(jsonPath("$.data.email").value("new-user@example.com"))
                .andExpect(jsonPath("$.data.status").value("active"));
    }

    @Test
    @DisplayName("§2.7 A-6 /users/me 匿名访问：认证未配置 → 503 拒绝（绝不匿名放行）")
    void me_anonymousWithoutAuthConfig_isRejected() throws Exception {
        mockMvc.perform(get("/api/v1/users/me"))
                .andExpect(status().isServiceUnavailable())
                .andExpect(jsonPath("$.code").value(50301));
    }

    // ------------------------------------------------------------------
    // E.2-D2：新增资料端点（E-1/E-2）在认证未配置时同样 fail-closed（503，不是匿名放行）
    // ------------------------------------------------------------------

    @Test
    @DisplayName("E.2-D2 E-1 GET /users/me/profile：认证未配置 → 503（守卫清单已登记，绝不匿名放行）")
    void getProfile_withoutAuthConfig_is503notAnonymous() throws Exception {
        mockMvc.perform(get("/api/v1/users/me/profile"))
                .andExpect(status().isServiceUnavailable())
                .andExpect(jsonPath("$.code").value(50301));
    }

    @Test
    @DisplayName("E.2-D2 E-2 PUT /users/me/profile：认证未配置 → 503（绝不匿名写档）")
    void putProfile_withoutAuthConfig_is503notAnonymous() throws Exception {
        mockMvc.perform(put("/api/v1/users/me/profile")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"headline\":\"匿名写入企图\"}"))
                .andExpect(status().isServiceUnavailable())
                .andExpect(jsonPath("$.code").value(50301));
    }

    // ------------------------------------------------------------------
    // E.3-A：简历模块在认证未配置时同样 fail-closed（503），绝不匿名可用
    // ------------------------------------------------------------------

    @Test
    @DisplayName("E.3-A GET /resumes：认证未配置 → 503（不匿名列出任何简历）")
    void listResumes_withoutAuthConfig_is503() throws Exception {
        mockMvc.perform(get("/api/v1/resumes"))
                .andExpect(status().isServiceUnavailable())
                .andExpect(jsonPath("$.code").value(50301));
    }

    @Test
    @DisplayName("E.3-A POST /resumes：认证未配置 → 503（绝不匿名上传）")
    void uploadResume_withoutAuthConfig_is503() throws Exception {
        org.springframework.mock.web.MockMultipartFile file =
                new org.springframework.mock.web.MockMultipartFile(
                        "file", "a.docx", "application/octet-stream", new byte[] {1, 2, 3});
        mockMvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders
                        .multipart("/api/v1/resumes").file(file))
                .andExpect(status().isServiceUnavailable())
                .andExpect(jsonPath("$.code").value(50301));
    }

    // ------------------------------------------------------------------
    // E.3-B：职位端点在认证未配置时 fail-closed（503），绝不匿名可用
    // ------------------------------------------------------------------

    @Test
    @DisplayName("E.3-B GET /jobs：认证未配置 → 503（不匿名列出职位）")
    void listJobs_withoutAuthConfig_is503() throws Exception {
        mockMvc.perform(get("/api/v1/jobs"))
                .andExpect(status().isServiceUnavailable())
                .andExpect(jsonPath("$.code").value(50301));
    }

    @Test
    @DisplayName("E.3-B POST /jobs：认证未配置 → 503（绝不匿名创建）")
    void createJob_withoutAuthConfig_is503() throws Exception {
        mockMvc.perform(post("/api/v1/jobs")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"title\":\"x\",\"company\":\"y\",\"jdText\":\"z\"}"))
                .andExpect(status().isServiceUnavailable())
                .andExpect(jsonPath("$.code").value(50301));
    }

    // ------------------------------------------------------------------
    // E.4-A：匹配端点在认证未配置时 fail-closed（503），绝不匿名可用
    // ------------------------------------------------------------------

    @Test
    @DisplayName("E.4-A POST /matches：认证未配置 → 503（不匿名匹配）")
    void createMatch_withoutAuthConfig_is503() throws Exception {
        mockMvc.perform(post("/api/v1/matches")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"resumeId\":1,\"resumeVersionId\":11,\"jobId\":1}"))
                .andExpect(status().isServiceUnavailable())
                .andExpect(jsonPath("$.code").value(50301));
    }

    // ------------------------------------------------------------------
    // E.4-D：事实层端点在认证未配置时 fail-closed（503），绝不匿名可用
    // ------------------------------------------------------------------

    @Test
    @DisplayName("E.4-D GET /claims：认证未配置 → 503（不匿名读取事实库）")
    void listClaims_withoutAuthConfig_is503() throws Exception {
        mockMvc.perform(get("/api/v1/claims"))
                .andExpect(status().isServiceUnavailable())
                .andExpect(jsonPath("$.code").value(50301));
    }

    @Test
    @DisplayName("E.4-D POST /claims：认证未配置 → 503（绝不匿名提交事实）")
    void submitClaim_withoutAuthConfig_is503() throws Exception {
        mockMvc.perform(post("/api/v1/claims")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"claimType\":\"skill\",\"claimText\":\"熟悉 Java\"}"))
                .andExpect(status().isServiceUnavailable())
                .andExpect(jsonPath("$.code").value(50301));
    }

    @Test
    @DisplayName("E.4-D 确认端点：认证未配置 → 503（绝不匿名确认事实）")
    void confirmClaim_withoutAuthConfig_is503() throws Exception {
        mockMvc.perform(post("/api/v1/claims/c_abc_v1/confirmation"))
                .andExpect(status().isServiceUnavailable())
                .andExpect(jsonPath("$.code").value(50301));
    }

    @Test
    @DisplayName("E.4-A GET /matches：认证未配置 → 503（不匿名列出匹配历史）")
    void listMatches_withoutAuthConfig_is503() throws Exception {
        mockMvc.perform(get("/api/v1/matches"))
                .andExpect(status().isServiceUnavailable())
                .andExpect(jsonPath("$.code").value(50301));
    }
}
