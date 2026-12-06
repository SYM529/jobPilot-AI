package com.jobpilot.user.web;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.time.Instant;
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

import com.jobpilot.auth.AuthTestFixtures;
import com.jobpilot.auth.config.AuthProperties;
import com.jobpilot.auth.identity.SecurityContextCurrentUserProvider;
import com.jobpilot.auth.token.JwtCodec;
import com.jobpilot.auth.token.JwtKeyRegistry;
import com.jobpilot.user.domain.UserProfile;
import com.jobpilot.user.repository.InMemoryUserProfileRepository;
import com.jobpilot.user.repository.UserProfileRepository;
import com.jobpilot.user.service.CurrentUserProvider;
import com.jobpilot.user.service.UserProfileService;

/**
 * 个人资料端点 HTTP 测试（E.2-D2，E.2-D1 U-1~U-7 逐项落实验证）。
 *
 * <p>真实服务链：Controller → UserProfileService → 测试替身仓储；
 * 身份由真实 {@code JwtCodec} 签发的 Bearer 令牌提供（过滤器经生产
 * {@code AuthWebConfiguration} 条件装配，属性来自本测试的 {@code properties}）。
 *
 * <p>预置：用户 7 已有档案；用户 42 无档案（GET → 40402 / PUT → 创建，U-2/U-5）。
 */
@WebMvcTest(
        controllers = {UserProfileController.class, MeController.class},
        // 过滤器注册为 @ConditionalOnProperty(primary-kid)：属性必须来自 Environment
        //（同 AuthEndpointTest 的 C4 教训）；密钥值仅为测试常量
        properties = {
                "app.auth.jwt.primary-kid=k1",
                // 编译期常量（32×0x11 的 base64），同 AuthEndpointTest 的 C4 处理
                "app.auth.jwt.keys.k1=ERERERERERERERERERERERERERERERERERERERERERE="
        })
@Import(UserProfileEndpointTest.Fixture.class)
class UserProfileEndpointTest {

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private JwtCodec jwtCodec;

    @Autowired
    private InMemoryUserProfileRepository profileRepository;

    /** 每个用例前重置档案仓储（消除用例顺序耦合；上下文本身被 Spring 缓存复用）。 */
    @BeforeEach
    void resetProfileRepository() {
        profileRepository.clear();
        profileRepository.seed(new UserProfile(
                1L, WITH_PROFILE, "已有标题", "已有描述", "重庆",
                List.of("Backend"), null,
                Instant.parse("2026-11-01T00:00:00Z")));
    }

    /** E.2-D1 裁决相关的预置常量：用户 7 有档案、用户 42 无档案。 */
    static final long WITH_PROFILE = 7L;

    static final long WITHOUT_PROFILE = 42L;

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
            return new JwtKeyRegistry(properties.getJwt().getPrimaryKid(), properties.getJwt().getKeys());
        }

        @Bean
        public JwtCodec jwtCodec(JwtKeyRegistry registry, AuthProperties properties) {
            return new JwtCodec(registry,
                    properties.getJwt().getIssuer(), properties.getJwt().getAudience(),
                    java.time.Clock.systemUTC());
        }

        @Bean
        public com.jobpilot.user.repository.UserRepository userRepository() {
            // MeController（A-6）依赖 UserRepository 且行缺失 → 401（其冻结语义）。
            // 预置账号 7 的行；密码哈希是占位串（本测试不发生登录验证）。
            com.jobpilot.user.repository.InMemoryUserRepository repository =
                    new com.jobpilot.user.repository.InMemoryUserRepository();
            repository.seed(new com.jobpilot.user.domain.User(
                            WITH_PROFILE, "user7@example.com", "用户七",
                            com.jobpilot.user.domain.UserStatus.ACTIVE,
                            Instant.parse("2026-11-01T00:00:00Z"), null),
                    "$argon2id$v=19$m=19456,t=2,p=1$stub$hash");
            return repository;
        }

        @Bean
        public UserProfileRepository userProfileRepository() {
            InMemoryUserProfileRepository repository = new InMemoryUserProfileRepository();
            repository.seed(new UserProfile(
                    1L, WITH_PROFILE, "已有标题", "已有描述", "重庆",
                    List.of("Backend"), null,
                    Instant.parse("2026-11-01T00:00:00Z")));
            return repository;
        }

        @Bean
        public CurrentUserProvider currentUserProvider() {
            // "已装配"Provider：无令牌 → 401（unconfigured 分支由 AuthUnconfiguredHttpTest 覆盖）
            return new SecurityContextCurrentUserProvider(true);
        }

        @Bean
        public UserProfileService userProfileService(
                CurrentUserProvider provider, UserProfileRepository repository) {
            return new UserProfileService(provider, repository);
        }

        /**
         * 生产 {@code JacksonStrictnessConfig} 的同型自定义器：全局拒绝未知字段。
         * {@code @WebMvcTest} 切片不加载 {@code com.jobpilot.config} 包的普通 @Configuration，
         * 不补上它就会偏离生产行为（C4 已实测未知字段会被静默忽略 → 200）。
         */
        @Bean
        public org.springframework.boot.jackson.autoconfigure.JsonMapperBuilderCustomizer failOnUnknownProperties() {
            return builder -> builder.enable(
                    tools.jackson.databind.DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES);
        }
    }

    private String bearerFor(long userId) {
        return "Bearer " + jwtCodec.issue(userId);
    }

    // ------------------------------------------------------------------
    // E-1 GET
    // ------------------------------------------------------------------

    @Test
    @DisplayName("U-1 E-1：GET 有档案 → 200，字段完整；null 列表呈现 null（U-7）")
    void getProfile_returnsOwnProfile() throws Exception {
        mockMvc.perform(get("/api/v1/users/me/profile").header("Authorization", bearerFor(WITH_PROFILE)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(0))
                .andExpect(jsonPath("$.data.headline").value("已有标题"))
                .andExpect(jsonPath("$.data.summary").value("已有描述"))
                .andExpect(jsonPath("$.data.targetRoles[0]").value("Backend"))
                // U-7：领域归一为 null 的列表，响应体呈现 JSON null（不是 []）
                .andExpect(jsonPath("$.data.workplacePrefs").value(org.hamcrest.Matchers.nullValue()))
                // 响应不含 id/userId/createdAt（B1 §3.2）
                .andExpect(jsonPath("$.data.id").doesNotExist())
                .andExpect(jsonPath("$.data.userId").doesNotExist())
                .andExpect(jsonPath("$.data.createdAt").doesNotExist());
    }

    @Test
    @DisplayName("U-5 E-1：GET 无档案 → 404 40402（不是 401，不是 500）")
    void getProfile_missing_is40402() throws Exception {
        mockMvc.perform(get("/api/v1/users/me/profile").header("Authorization", bearerFor(WITHOUT_PROFILE)))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value(40402));
    }

    @Test
    @DisplayName("匿名请求不能访问（GET 与 PUT 都是受保护端点）")
    void anonymous_isRejected() throws Exception {
        mockMvc.perform(get("/api/v1/users/me/profile"))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value(40101));
        mockMvc.perform(put("/api/v1/users/me/profile")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{}"))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value(40101));
    }

    // ------------------------------------------------------------------
    // E-2 PUT（upsert，U-2）
    // ------------------------------------------------------------------

    @Test
    @DisplayName("U-2 E-2：PUT 无档案 → 首次创建，200 返回持久化结果；随后 GET 可读")
    void putProfile_missing_creates() throws Exception {
        String body = "{\"headline\":\"首次建档\",\"summary\":\"简介\","
                + "\"location\":\"成都\",\"targetRoles\":[\"Dev\"],\"workplacePrefs\":[]}";
        mockMvc.perform(put("/api/v1/users/me/profile")
                        .header("Authorization", bearerFor(WITHOUT_PROFILE))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(0))
                .andExpect(jsonPath("$.data.headline").value("首次建档"))
                .andExpect(jsonPath("$.data.targetRoles[0]").value("Dev"))
                // U-7：空数组请求归一为 null，响应呈现 null
                .andExpect(jsonPath("$.data.workplacePrefs").value(org.hamcrest.Matchers.nullValue()));

        // 回读：数据确实持久化（不是内存假成功）
        mockMvc.perform(get("/api/v1/users/me/profile").header("Authorization", bearerFor(WITHOUT_PROFILE)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.headline").value("首次建档"));
    }

    @Test
    @DisplayName("U-2 E-2：PUT 已有档案 → 整体替换；未提交字段被清空（缺省 ≠ 隐式 PATCH）")
    void putProfile_existing_replacesWholeProfile() throws Exception {
        // 只提交 headline；summary/location/targetRoles/workplacePrefs 缺省 = 清空
        String body = "{\"headline\":\"替换后\"}";
        mockMvc.perform(put("/api/v1/users/me/profile")
                        .header("Authorization", bearerFor(WITH_PROFILE))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.headline").value("替换后"))
                .andExpect(jsonPath("$.data.summary").value(org.hamcrest.Matchers.nullValue()))
                .andExpect(jsonPath("$.data.location").value(org.hamcrest.Matchers.nullValue()))
                .andExpect(jsonPath("$.data.targetRoles").value(org.hamcrest.Matchers.nullValue()))
                .andExpect(jsonPath("$.data.workplacePrefs").value(org.hamcrest.Matchers.nullValue()));
    }

    @Test
    @DisplayName("隔离：用户 42 的 PUT 创建自己的行，用户 7 的档案不受影响")
    void putProfile_isolatedFromOtherUsers() throws Exception {
        mockMvc.perform(put("/api/v1/users/me/profile")
                        .header("Authorization", bearerFor(WITHOUT_PROFILE))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"headline\":\"42的档案\"}"))
                .andExpect(status().isOk());

        // 用户 7 的档案仍是原值（无法从 HTTP 指定改写他人）
        mockMvc.perform(get("/api/v1/users/me/profile").header("Authorization", bearerFor(WITH_PROFILE)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.headline").value("已有标题"));
    }

    // ------------------------------------------------------------------
    // 校验与错误码（U-3/U-4/U-5；40001 + data.errors[]）
    // ------------------------------------------------------------------

    @Test
    @DisplayName("U-3/U-4 校验：summary 超限 / 数组超限 → 400 40001 + data.errors[] 字段明细")
    void putProfile_violations_is40001WithFieldDetails() throws Exception {
        String overSummary = "{\"summary\":\"" + "长".repeat(2001) + "\"}";
        mockMvc.perform(put("/api/v1/users/me/profile")
                        .header("Authorization", bearerFor(WITH_PROFILE))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(overSummary))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(40001))
                .andExpect(jsonPath("$.data.errors[0].field").value("summary"));

        String overArray = "{\"targetRoles\":[\""
                + "长".repeat(101) + "\"]}";
        mockMvc.perform(put("/api/v1/users/me/profile")
                        .header("Authorization", bearerFor(WITH_PROFILE))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(overArray))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(40001))
                // 容器元素校验的违规路径带下标：targetRoles[0]
                .andExpect(jsonPath("$.data.errors[0].field",
                        org.hamcrest.Matchers.startsWith("targetRoles")));
    }

    @Test
    @DisplayName("请求体不得指定归属：未知字段 userId 被拒绝（全局 FAIL_ON_UNKNOWN_PROPERTIES → 400 40002）")
    void putProfile_bodyWithUserId_isRejected() throws Exception {
        String body = "{\"userId\":7,\"headline\":\"越权\"}";
        mockMvc.perform(put("/api/v1/users/me/profile")
                        .header("Authorization", bearerFor(WITH_PROFILE))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(40002));
        // 且未产生任何写入
        mockMvc.perform(get("/api/v1/users/me/profile").header("Authorization", bearerFor(WITH_PROFILE)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.headline").value("已有标题"));
    }

    @Test
    @DisplayName("JSON 类型错误：targetRoles 传字符串而非数组 → 400 40002（不静默当空处理）")
    void putProfile_wrongJsonType_isRejected() throws Exception {
        String body = "{\"headline\":\"类型错误\",\"targetRoles\":\"Java\"}";
        mockMvc.perform(put("/api/v1/users/me/profile")
                        .header("Authorization", bearerFor(WITH_PROFILE))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(40002));

        // 类型错误不得被当成"清空"落库：原值必须原样保留
        mockMvc.perform(get("/api/v1/users/me/profile").header("Authorization", bearerFor(WITH_PROFILE)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.headline").value("已有标题"))
                .andExpect(jsonPath("$.data.targetRoles[0]").value("Backend"));
    }

    @Test
    @DisplayName("JSON 语法错误：截断的请求体 → 400 40002，且不写入")
    void putProfile_malformedJson_isRejected() throws Exception {
        mockMvc.perform(put("/api/v1/users/me/profile")
                        .header("Authorization", bearerFor(WITH_PROFILE))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"summary\": "))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(40002));

        mockMvc.perform(get("/api/v1/users/me/profile").header("Authorization", bearerFor(WITH_PROFILE)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.summary").value("已有描述"));
    }

    @Test
    @DisplayName("A-6 不受影响：/users/me 响应契约保持原样（账号资源 ≠ 档案资源）")
    void meEndpoint_unchanged() throws Exception {
        mockMvc.perform(get("/api/v1/users/me").header("Authorization", bearerFor(WITH_PROFILE)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.email").exists())
                .andExpect(jsonPath("$.data.status").exists())
                // 账号资源不含档案字段（两者未合并）
                .andExpect(jsonPath("$.data.headline").doesNotExist())
                .andExpect(jsonPath("$.data.summary").doesNotExist());
    }
}
