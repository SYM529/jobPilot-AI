package com.jobpilot.auth.web;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.boot.web.servlet.FilterRegistrationBean;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.context.WebApplicationContext;

import com.jobpilot.auth.AuthTestFixtures;
import com.jobpilot.auth.identity.JwtAuthenticationFilter;
import com.jobpilot.auth.session.RefreshTokens;
import com.jobpilot.auth.session.RotationKeyHeader;
import com.jobpilot.auth.token.JwtCodec;
import com.jobpilot.user.web.MeController;
import com.jobpilot.user.web.UserController;
import com.nimbusds.jose.JWSAlgorithm;

import jakarta.servlet.http.Cookie;

/**
 * 认证 HTTP 端点语义（E.2-C2-c，契约 A-2/A-3/A-4/A-5/A-6）。
 *
 * <p>链路为<b>真实服务层</b>（真 Argon2id + 真 Nimbus + 测试替身仓储，见
 * {@link AuthEndpointTestConfig}）；MockMvc 手动挂载真实 JWT 过滤器，
 * 覆盖「令牌 → 过滤器 → SecurityContext → Provider → 端点」完整传递链。
 * 数据库级语义（唯一键、行锁）仍属 BLOCKED 集成测试。
 */
@WebMvcTest(
        controllers = {
                AuthController.class, MeController.class, UserController.class,
                AuthEndpointTest.ProbeController.class},
        // AuthController / 过滤器注册均为 @ConditionalOnProperty(primary-kid) 条件装配
        // （E.2-C4 修正：未配置认证时这些端点保持未注册）。本测试模拟"认证已配置"的环境，
        // 属性必须来自 Environment 而非 Bean（注解值要求编译期常量，故内联字面量）。
        // 该字面量 = AuthTestFixtures.primarySecret()（32 字节 0x11）的 Base64，
        // 由 secretLiteralMatchesFixtures 测试锁定，防止两处漂移；不写入任何配置文件。
        properties = {
                "app.auth.jwt.primary-kid=k1",
                "app.auth.jwt.keys.k1=ERERERERERERERERERERERERERERERERERERERERERE="
        })
@Import({AuthEndpointTestConfig.class, AuthEndpointTest.ProbeController.class})
class AuthEndpointTest {

    @Autowired
    private WebApplicationContext context;

    @Autowired
    private FilterRegistrationBean<JwtAuthenticationFilter> jwtFilterRegistration;

    @Autowired
    private JwtCodec jwtCodec;

    @Autowired
    private com.jobpilot.user.repository.UserRepository userRepository;

    private MockMvc mockMvc;

    /** 公开端点探针：验证过滤器在场不破坏匿名访问（拦截器清单不含它）。 */
    @RestController
    static class ProbeController {
        @GetMapping("/api/v1/_probe/public")
        public com.jobpilot.common.api.ApiResponse<Void> publicProbe() {
            return com.jobpilot.common.api.ApiResponse.ok(null, "probe");
        }
    }

    // A-1 注册用唯一邮箱（fixture 之外，避免与预置账号撞唯一键）
    private static String uniqueEmail() {
        return "c4-it-" + java.util.UUID.randomUUID() + "@example.com";
    }

    @BeforeEach
    void setUp() {
        mockMvc = MockMvcBuilders.webAppContextSetup(context)
                .addFilters(jwtFilterRegistration.getFilter())
                .build();
    }

    /** 登录并返回（accessToken, refreshCookie, rotationKey）。 */
    private record Session(String accessToken, Cookie refreshCookie, String rotationKey) {
    }

    private Session login() throws Exception {
        MvcResult result = mockMvc.perform(post("/api/v1/auth/sessions")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"email\":\"user@example.com\",\"password\":\""
                                + AuthEndpointTestConfig.PASSWORD + "\"}"))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.code").value(0))
                .andExpect(jsonPath("$.data.tokenType").value("Bearer"))
                .andExpect(jsonPath("$.data.expiresIn").value(7200))
                .andReturn();
        String body = result.getResponse().getContentAsString(StandardCharsets.UTF_8);
        String accessToken = com.jayway.jsonpath.JsonPath.read(body, "$.data.accessToken");
        String rotationKey = com.jayway.jsonpath.JsonPath.read(body, "$.data.rotationKey");
        String setCookie = result.getResponse().getHeader("Set-Cookie");
        String tokenValue = setCookie.substring(
                setCookie.indexOf(RefreshCookieWriter.COOKIE_NAME + "=")
                        + (RefreshCookieWriter.COOKIE_NAME + "=").length());
        if (tokenValue.contains(";")) {
            tokenValue = tokenValue.substring(0, tokenValue.indexOf(';'));
        }
        return new Session(
                accessToken, new Cookie(RefreshCookieWriter.COOKIE_NAME, tokenValue), rotationKey);
    }

    // ------------------------------------------------------------------
    // A-2 登录
    // ------------------------------------------------------------------

    @Test
    @DisplayName("A-2 登录成功：201 + Bearer + expiresIn=7200 + 契约属性的 refresh cookie")
    void login_success() throws Exception {
        MvcResult result = mockMvc.perform(post("/api/v1/auth/sessions")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"email\":\"user@example.com\",\"password\":\""
                                + AuthEndpointTestConfig.PASSWORD + "\"}"))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.code").value(0))
                .andExpect(jsonPath("$.data.accessToken").isNotEmpty())
                .andExpect(jsonPath("$.data.tokenType").value("Bearer"))
                .andExpect(jsonPath("$.data.expiresIn").value(7200))
                .andReturn();

        String setCookie = result.getResponse().getHeader("Set-Cookie");
        assertThat(setCookie)
                .startsWith("jp_refresh=")
                .contains("HttpOnly", "Secure", "SameSite=Strict",
                        "Path=/api/v1/auth", "Max-Age=2592000");
    }

    @Test
    @DisplayName("A-2 + Q-04：登录邮箱大小写/空白被统一规范化")
    void login_appliesEmailNormalization() throws Exception {
        mockMvc.perform(post("/api/v1/auth/sessions")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"email\":\"  USER@Example.COM \",\"password\":\""
                                + AuthEndpointTestConfig.PASSWORD + "\"}"))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.code").value(0));
    }

    @Test
    @DisplayName("A-2 防枚举：不存在邮箱与错误密码对外完全一致（401 40102，同一文案）")
    void login_unknownEmail_andWrongPassword_areIdentical() throws Exception {
        MvcResult unknown = mockMvc.perform(post("/api/v1/auth/sessions")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"email\":\"nobody@example.com\",\"password\":\"whatever-pass-1\"}"))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value(40102))
                .andReturn();
        MvcResult wrong = mockMvc.perform(post("/api/v1/auth/sessions")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"email\":\"user@example.com\",\"password\":\"wrong-pass-999\"}"))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value(40102))
                .andReturn();

        assertThat(unknown.getResponse().getContentAsString(StandardCharsets.UTF_8))
                .contains("\"message\":\"邮箱或密码错误\"");
        assertThat(extractMessage(unknown)).isEqualTo(extractMessage(wrong));
        // 无 cookie 下发
        assertThat(unknown.getResponse().getHeader("Set-Cookie")).isNull();
    }

    @Test
    @DisplayName("A-2 B-06：停用账号 + 错误密码 → 401 而非 422（状态检查在密码验证之后）")
    void login_disabledWithWrongPassword_is401Not422() throws Exception {
        mockMvc.perform(post("/api/v1/auth/sessions")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"email\":\"disabled@example.com\",\"password\":\"wrong-pass-999\"}"))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value(40102));
    }

    @Test
    @DisplayName("A-2 B-06：停用账号 + 正确密码 → 422 42202")
    void login_disabledWithCorrectPassword_is42202() throws Exception {
        mockMvc.perform(post("/api/v1/auth/sessions")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"email\":\"disabled@example.com\",\"password\":\""
                                + AuthEndpointTestConfig.PASSWORD + "\"}"))
                .andExpect(status().isUnprocessableEntity())
                .andExpect(jsonPath("$.code").value(42202))
                .andExpect(jsonPath("$.message").value("账号已停用，请联系管理员"));
    }

    @Test
    @DisplayName("A-2：已删除账号 + 正确密码 → 401（视同不存在，不返回'已注销'）")
    void login_deletedAccount_is401() throws Exception {
        mockMvc.perform(post("/api/v1/auth/sessions")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"email\":\"deleted@example.com\",\"password\":\""
                                + AuthEndpointTestConfig.PASSWORD + "\"}"))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value(40102));
    }

    // ------------------------------------------------------------------
    // A-3 轮换
    // ------------------------------------------------------------------

    @Test
    @DisplayName("A-3 C-07：缺 X-Requested-With → 403 40301，且 refresh 未被消费（之后带头仍能轮换）")
    void rotate_missingCsrfHeader_is403_andTokenNotConsumed() throws Exception {
        Session session = login();

        mockMvc.perform(post("/api/v1/auth/sessions/rotations").cookie(session.refreshCookie()))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value(40301))
                .andExpect(jsonPath("$.message").value("请求来源不可信"));

        // 未被消费：带上 CSRF 头后同一 cookie 仍可轮换成功
        mockMvc.perform(post("/api/v1/auth/sessions/rotations")
                        .header(RefreshCookieWriter.CSRF_HEADER, RefreshCookieWriter.CSRF_HEADER_VALUE)
                        .cookie(session.refreshCookie()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(0))
                .andExpect(jsonPath("$.data.accessToken").isNotEmpty());
    }

    @Test
    @DisplayName("A-3 轮换成功：200 + 新 access token + 新 cookie；窗口内重放旧 cookie → 409 40901")
    void rotate_success_thenConcurrentReplayIs409() throws Exception {
        Session session = login();

        MvcResult rotated = mockMvc.perform(post("/api/v1/auth/sessions/rotations")
                        .header(RefreshCookieWriter.CSRF_HEADER, RefreshCookieWriter.CSRF_HEADER_VALUE)
                        .cookie(session.refreshCookie()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(0))
                .andExpect(jsonPath("$.data.tokenType").value("Bearer"))
                .andReturn();
        assertThat(rotated.getResponse().getHeader("Set-Cookie")).startsWith("jp_refresh=");

        // 同一旧 cookie 在 10 秒窗口内再次使用 → CONCURRENT_REFRESH 409（family 未撤销）
        mockMvc.perform(post("/api/v1/auth/sessions/rotations")
                        .header(RefreshCookieWriter.CSRF_HEADER, RefreshCookieWriter.CSRF_HEADER_VALUE)
                        .cookie(session.refreshCookie()))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value(40901))
                .andExpect(jsonPath("$.message").value("刷新冲突，请重试"));

        // family 未被撤销：新 cookie 仍可轮换
        String newCookieValue = rotated.getResponse().getHeader("Set-Cookie");
        String newToken = newCookieValue.substring(
                newCookieValue.indexOf(RefreshCookieWriter.COOKIE_NAME + "=")
                        + (RefreshCookieWriter.COOKIE_NAME + "=").length());
        newToken = newToken.substring(0, newToken.indexOf(';'));
        mockMvc.perform(post("/api/v1/auth/sessions/rotations")
                        .header(RefreshCookieWriter.CSRF_HEADER, RefreshCookieWriter.CSRF_HEADER_VALUE)
                        .cookie(new Cookie(RefreshCookieWriter.COOKIE_NAME, newToken)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(0));
    }

    @Test
    @DisplayName("A-3：无 cookie / 未知令牌 → 401 40103，统一'会话已失效'文案")
    void rotate_withoutCookie_is40103() throws Exception {
        mockMvc.perform(post("/api/v1/auth/sessions/rotations")
                        .header(RefreshCookieWriter.CSRF_HEADER, RefreshCookieWriter.CSRF_HEADER_VALUE))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value(40103));

        mockMvc.perform(post("/api/v1/auth/sessions/rotations")
                        .header(RefreshCookieWriter.CSRF_HEADER, RefreshCookieWriter.CSRF_HEADER_VALUE)
                        .cookie(new Cookie(RefreshCookieWriter.COOKIE_NAME,
                                "garbage-not-a-real-token-at-all-0000000000000000")))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value(40103));
    }

    @Test
    @DisplayName("防漂移：@WebMvcTest 内联的密钥字面量必须与夹具密钥一致")
    void secretLiteralMatchesFixtures() {
        assertThat(AuthTestFixtures.b64(AuthTestFixtures.primarySecret()))
                .isEqualTo("ERERERERERERERERERERERERERERERERERERERERERE=");
    }

    // ------------------------------------------------------------------
    // A-1 注册（E.2-C4，契约已批准）
    // ------------------------------------------------------------------

    @Test
    @DisplayName("A-1 注册成功：201 + 规范化 email + active + createdAt；不含 id、不含密码、不自动登录")
    void register_success() throws Exception {
        String email = uniqueEmail();
        MvcResult result = mockMvc.perform(post("/api/v1/users")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"email\":\"  " + email.toUpperCase() + " \","
                                + "\"password\":\"correct-horse-42\",\"displayName\":\"新用户\"}"))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.code").value(0))
                .andExpect(jsonPath("$.data.email").value(email))
                .andExpect(jsonPath("$.data.displayName").value("新用户"))
                .andExpect(jsonPath("$.data.status").value("active"))
                .andExpect(jsonPath("$.data.createdAt").isNotEmpty())
                .andExpect(jsonPath("$.data.id").doesNotExist())
                .andExpect(jsonPath("$.data.password").doesNotExist())
                .andExpect(jsonPath("$.data.passwordHash").doesNotExist())
                .andReturn();

        // 契约 A-1：不自动登录——无令牌、无 cookie
        assertThat(result.getResponse().getHeader("Set-Cookie")).isNull();

        // 注册后可用相同凭据登录（真实链路衔接 A-1 → A-2）
        mockMvc.perform(post("/api/v1/auth/sessions")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"email\":\"" + email + "\",\"password\":\"correct-horse-42\"}"))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.data.accessToken").isNotEmpty());
    }

    @Test
    @DisplayName("A-1 重复邮箱 → 409 40902（数据库唯一键保障；并发级属 BLOCKED）")
    void register_duplicateEmail_is40902() throws Exception {
        String email = uniqueEmail();
        mockMvc.perform(post("/api/v1/users")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"email\":\"" + email + "\",\"password\":\"correct-horse-42\",\"displayName\":\"甲\"}"))
                .andExpect(status().isCreated());

        mockMvc.perform(post("/api/v1/users")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"email\":\"" + email.toUpperCase() + "\",\"password\":\"correct-horse-42\",\"displayName\":\"乙\"}"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value(40902))
                .andExpect(jsonPath("$.message").value("该邮箱已被注册"));
    }

    @Test
    @DisplayName("A-1 字段校验 → 400 40001 + data.errors[]（DTO 层：password/displayName）")
    void register_validationErrors_is40001() throws Exception {
        mockMvc.perform(post("/api/v1/users")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"email\":\"not-an-email\",\"password\":\"short\",\"displayName\":\"\"}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(40001))
                .andExpect(jsonPath("$.data.errors[*].field",
                        org.hamcrest.Matchers.hasItems("password", "displayName")));
    }

    @Test
    @DisplayName("A-1 邮箱形态非法 → 400 40001（服务层、于规范化之后校验，无字段明细）")
    void register_malformedEmail_is40001() throws Exception {
        mockMvc.perform(post("/api/v1/users")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"email\":\"not-an-email\",\"password\":\"correct-horse-42\",\"displayName\":\"合法\"}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(40001));
    }

    @Test
    @DisplayName("公开端点：注册无需认证（守卫清单不含 POST /api/v1/users）")
    void register_isPublic() throws Exception {
        // 无 Authorization 头的成功注册即证明公开可达（与 me_withoutToken 的 401 形成对照）
        mockMvc.perform(post("/api/v1/users")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"email\":\"" + uniqueEmail() + "\",\"password\":\"correct-horse-42\",\"displayName\":\"公开\"}"))
                .andExpect(status().isCreated());
    }

    // ------------------------------------------------------------------
    // A-4 / A-5 登出
    // ------------------------------------------------------------------

    @Test
    @DisplayName("A-4 登出当前设备：幂等恒 200 + 清除 cookie（Max-Age=0）")
    void logoutCurrent_isIdempotentAlways200() throws Exception {
        Session session = login();

        MvcResult first = mockMvc.perform(delete("/api/v1/auth/sessions/current").cookie(session.refreshCookie()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(0))
                .andReturn();
        assertThat(first.getResponse().getHeader("Set-Cookie")).contains("Max-Age=0");

        // 重复登出 / 无 cookie / 已撤销 cookie → 一律 200
        mockMvc.perform(delete("/api/v1/auth/sessions/current").cookie(session.refreshCookie()))
                .andExpect(status().isOk());
        mockMvc.perform(delete("/api/v1/auth/sessions/current"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(0));
    }

    @Test
    @DisplayName("A-5 登出全部设备：无 access token → 401；有 → 200 且该用户 refresh 全部失效")
    void logoutAll_requiresAuth_andRevokesAllFamilies() throws Exception {
        Session session = login();

        mockMvc.perform(delete("/api/v1/auth/sessions"))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value(40101));

        mockMvc.perform(delete("/api/v1/auth/sessions")
                        .header("Authorization", "Bearer " + session.accessToken()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(0));

        // 该用户 refresh 已被撤销：轮换 → 401 40103
        mockMvc.perform(post("/api/v1/auth/sessions/rotations")
                        .header(RefreshCookieWriter.CSRF_HEADER, RefreshCookieWriter.CSRF_HEADER_VALUE)
                        .cookie(session.refreshCookie()))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value(40103));
    }

    // ------------------------------------------------------------------
    // A-6 /users/me 与过滤器的令牌边界
    // ------------------------------------------------------------------

    @Test
    @DisplayName("A-6：合法令牌 → 200 返回 email/displayName/status/createdAt，不含 id；伪造头被忽略")
    void me_success_andForgedIdentityIgnored() throws Exception {
        Session session = login();

        mockMvc.perform(get("/api/v1/users/me")
                        .header("Authorization", "Bearer " + session.accessToken())
                        .header("X-User-Id", "999")
                        .param("userId", "999"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(0))
                .andExpect(jsonPath("$.data.email").value("user@example.com"))
                .andExpect(jsonPath("$.data.displayName").value("张三"))
                .andExpect(jsonPath("$.data.status").value("active"))
                .andExpect(jsonPath("$.data.createdAt").isNotEmpty())
                .andExpect(jsonPath("$.data.id").doesNotExist());
    }

    @Test
    @DisplayName("过滤器：无令牌访问受保护端点 → 401 40101（过滤器在场，守卫拒绝）")
    void me_withoutToken_is401() throws Exception {
        mockMvc.perform(get("/api/v1/users/me"))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value(40101))
                .andExpect(jsonPath("$.message").value("凭证无效"));
    }

    @Test
    @DisplayName("过滤器：错误签名 / alg:none / 过期 / iss 错误 → 401 40101，响应不解释原因")
    void me_invalidTokens_areRejectedUniformly() throws Exception {
        Session session = login();
        String[] badTokens = {
                session.accessToken().substring(0, session.accessToken().length() - 4) + "AAAA",
                AuthTestFixtures.unsecuredToken("none", AuthTestFixtures.validClaims(7L)),
                AuthTestFixtures.sign(JWSAlgorithm.HS256, AuthTestFixtures.PRIMARY_KID,
                        AuthTestFixtures.claims(7L, AuthTestFixtures.NOW.minus(Duration.ofHours(3)),
                                AuthTestFixtures.NOW.minus(Duration.ofHours(1))),
                        AuthTestFixtures.primarySecret()),
                AuthTestFixtures.sign(JWSAlgorithm.HS256, AuthTestFixtures.PRIMARY_KID,
                        withIssuer("evil"), AuthTestFixtures.primarySecret())
        };
        for (String bad : badTokens) {
            mockMvc.perform(get("/api/v1/users/me").header("Authorization", "Bearer " + bad))
                    .andExpect(status().isUnauthorized())
                    .andExpect(jsonPath("$.code").value(40101))
                    .andExpect(jsonPath("$.message").value("凭证无效"));
        }
    }

    @Test
    @DisplayName("A-6 契约：disabled 用户的有效令牌 → 200 且 status=disabled（≤2h 窗口行为）")
    void me_disabledUser_exposesDisabledStatus() throws Exception {
        // 登录被 422 拒绝 ⇒ 无法从 HTTP 获得令牌；直接签发（F-02 锁定行为：停用后旧 access 仍可用）
        long disabledId = userRepository
                .findByEmail(AuthEndpointTestConfig.DISABLED_EMAIL).orElseThrow().id();
        String token = jwtCodec.issue(disabledId);
        mockMvc.perform(get("/api/v1/users/me").header("Authorization", "Bearer " + token))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.email").value("disabled@example.com"))
                .andExpect(jsonPath("$.data.status").value("disabled"));
    }

    @Test
    @DisplayName("公开端点：过滤器在场时匿名 GET 仍 200（受保护清单不含它）")
    void publicEndpoint_remainsAnonymousAccessible() throws Exception {
        mockMvc.perform(get("/api/v1/_probe/public"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(0));
    }

    @Test
    @DisplayName("数据库故障不转为登录成功：仓储抛异常 → 500 通用文案（不泄露内部）")
    void repositoryFailure_doesNotBecomeSuccess() throws Exception {
        // 真实服务链下数据库故障无法注入（替身不故障）；此场景的单元级验证见
        // AuthServiceTest.repositoryFailure_neverReturnsSuccess 与 SessionServiceTest.consumeMiss_*。
        // HTTP 层的 500 兜底由 GlobalExceptionHandlerTest.unexpectedException_* 覆盖。
        org.junit.jupiter.api.Assumptions.assumeTrue(false,
                "NOT_RUN：数据库故障注入属 BLOCKED 集成测试范围（真实 JDBC 层无法在替身上模拟）");
        assertThat(true).isTrue();
    }

    // ------------------------------------------------------------------
    // E.22-A-R3e：rotationKey 与幂等回放
    // ------------------------------------------------------------------

    @Test
    @DisplayName("R3e 登录：响应体包含 43 字符 rotationKey")
    void login_includesRotationKey() throws Exception {
        Session session = login();
        assertThat(session.rotationKey()).hasSize(43).matches("[A-Za-z0-9_-]{43}");
    }

    @Test
    @DisplayName("R3e 同旧 cookie + 同 rotationKey 重放 → 200 且返回同一 refresh token")
    void rotate_sameKey_replaysSameSuccessor() throws Exception {
        Session session = login();

        MvcResult first = rotateWithKey(session.refreshCookie(), session.rotationKey());
        String firstSetCookie = first.getResponse().getHeader("Set-Cookie");
        MvcResult replay = rotateWithKey(session.refreshCookie(), session.rotationKey());

        assertThat(replay.getResponse().getHeader("Set-Cookie")).isEqualTo(firstSetCookie);
    }

    @Test
    @DisplayName("R3e 同旧 cookie + 不同 rotationKey → 409，family 未撤销（新 cookie 仍可轮换）")
    void rotate_differentKey_is409_andFamilySurvives() throws Exception {
        Session session = login();
        MvcResult first = rotateWithKey(session.refreshCookie(), session.rotationKey());

        mockMvc.perform(post("/api/v1/auth/sessions/rotations")
                        .header(RefreshCookieWriter.CSRF_HEADER, RefreshCookieWriter.CSRF_HEADER_VALUE)
                        .header(RotationKeyHeader.NAME, RefreshTokens.generate())
                        .cookie(session.refreshCookie()))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value(40901));

        // family 未被撤销：首次轮换下发的新 cookie 用原 key 仍可继续
        rotateWithKey(cookieFrom(first), session.rotationKey());
    }

    @Test
    @DisplayName("R3e 非法格式的 rotationKey 按缺头处理 → 409（不是 40001）")
    void rotate_malformedKey_ignoredAsAbsent() throws Exception {
        Session session = login();
        rotateWithKey(session.refreshCookie(), session.rotationKey());

        mockMvc.perform(post("/api/v1/auth/sessions/rotations")
                        .header(RefreshCookieWriter.CSRF_HEADER, RefreshCookieWriter.CSRF_HEADER_VALUE)
                        .header(RotationKeyHeader.NAME, "broken-key")
                        .cookie(session.refreshCookie()))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value(40901));
    }

    private MvcResult rotateWithKey(Cookie cookie, String rotationKey) throws Exception {
        org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder request =
                post("/api/v1/auth/sessions/rotations")
                        .header(RefreshCookieWriter.CSRF_HEADER, RefreshCookieWriter.CSRF_HEADER_VALUE)
                        .cookie(cookie);
        if (rotationKey != null) {
            request.header(RotationKeyHeader.NAME, rotationKey);
        }
        return mockMvc.perform(request)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(0))
                .andReturn();
    }

    private static Cookie cookieFrom(MvcResult result) {
        String setCookie = result.getResponse().getHeader("Set-Cookie");
        String value = setCookie.substring(
                setCookie.indexOf(RefreshCookieWriter.COOKIE_NAME + "=")
                        + (RefreshCookieWriter.COOKIE_NAME + "=").length());
        if (value.contains(";")) {
            value = value.substring(0, value.indexOf(';'));
        }
        return new Cookie(RefreshCookieWriter.COOKIE_NAME, value);
    }

    private static String extractMessage(MvcResult result) throws Exception {
        return com.jayway.jsonpath.JsonPath.read(
                result.getResponse().getContentAsString(StandardCharsets.UTF_8), "$.message");
    }

    private static java.util.Map<String, Object> withIssuer(String issuer) {
        java.util.Map<String, Object> claims = AuthTestFixtures.validClaims(7L);
        claims.put("iss", issuer);
        return claims;
    }
}
