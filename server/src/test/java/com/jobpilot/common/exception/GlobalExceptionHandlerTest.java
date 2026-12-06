package com.jobpilot.common.exception;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.hasItems;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import com.jobpilot.common.api.ApiErrorCode;
import com.jobpilot.common.api.ApiResponse;

import jakarta.validation.Valid;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;

/**
 * 全局异常处理测试（E.2-A1）。
 *
 * <p>使用**测试内**的 {@link ProbeController} 触发各类异常，避免为了测试而在生产代码里
 * 埋设"故意失败"的接口。探针控制器是测试类的静态内部类，不会被主应用的组件扫描发现。
 *
 * <p>全程使用 {@code @WebMvcTest} 切片：不建数据源、不连 MySQL、不启用定时任务。
 */
@WebMvcTest(controllers = GlobalExceptionHandlerTest.ProbeController.class)
@Import(GlobalExceptionHandlerTest.ProbeController.class)
class GlobalExceptionHandlerTest {

    /** 用于断言"内部细节未泄露"的哨兵字符串。 */
    private static final String SECRET_MARKER = "secret-internal-marker-42";

    @Autowired
    private MockMvc mockMvc;

    @Test
    @DisplayName("请求体校验失败：400 + 业务码 40001 + 明细在 data.errors")
    void validationFailure_returnsFieldViolations() throws Exception {
        mockMvc.perform(post("/api/v1/_probe/validate")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"name\":\"\",\"age\":0}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(40001))
                .andExpect(jsonPath("$.data.errors[*].field", hasItems("name", "age")))
                .andExpect(jsonPath("$.requestId").isNotEmpty());
    }

    @Test
    @DisplayName("请求体无法解析：400 + 业务码 40002，且不回显 Jackson 细节")
    void malformedBody_returns40002() throws Exception {
        MvcResult result = mockMvc.perform(post("/api/v1/_probe/validate")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"name\":"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(40002))
                .andReturn();

        assertThat(result.getResponse().getContentAsString())
                .doesNotContain("JsonParseException")
                .doesNotContain("jackson");
    }

    @Test
    @DisplayName("路径参数类型错误：400 + 业务码 40003，仅回显参数名")
    void typeMismatch_returns40003() throws Exception {
        mockMvc.perform(get("/api/v1/_probe/int/abc"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(40003))
                .andExpect(jsonPath("$.message").value("参数类型错误：value"));
    }

    @Test
    @DisplayName("业务异常：使用异常自身的 HTTP 状态与业务码")
    void businessException_usesDeclaredStatusAndCode() throws Exception {
        mockMvc.perform(get("/api/v1/_probe/business"))
                .andExpect(status().isUnprocessableEntity())
                .andExpect(jsonPath("$.code").value(42201))
                .andExpect(jsonPath("$.message").value("名额已满"))
                .andExpect(jsonPath("$.data").doesNotExist());
    }

    @Test
    @DisplayName("E.10-C / N-8 版本上限：专用码 42211 + HTTP 422 + 明确消息（不与 42201 混淆）")
    void versionLimitReached_usesDedicatedCode() throws Exception {
        MvcResult result = mockMvc.perform(get("/api/v1/_probe/version-limit"))
                .andExpect(status().isUnprocessableEntity())
                .andExpect(jsonPath("$.code").value(42211))
                .andExpect(jsonPath("$.message").value("材料版本数量已达上限（50），无法继续创建"))
                .andExpect(jsonPath("$.data").doesNotExist())
                .andExpect(jsonPath("$.requestId").isNotEmpty())
                .andReturn();
        // 与泛型业务码可区分：不是 42201
        assertThat(result.getResponse().getContentAsString()).doesNotContain("\"code\":42201");
    }

    @Test
    @DisplayName("未预期异常：500 + 通用消息，不泄露异常类型、消息或堆栈")
    void unexpectedException_doesNotLeakInternals() throws Exception {
        MvcResult result = mockMvc.perform(get("/api/v1/_probe/boom"))
                .andExpect(status().isInternalServerError())
                .andExpect(jsonPath("$.code").value(50001))
                .andExpect(jsonPath("$.message").value("服务内部错误"))
                .andReturn();

        String body = result.getResponse().getContentAsString();
        assertThat(body)
                .doesNotContain(SECRET_MARKER)
                .doesNotContain("IllegalStateException")
                .doesNotContain("java.lang")
                .doesNotContain("at com.jobpilot");
    }

    // ------------------------------------------------------------------
    // E.2-C2-a：认证错误码在 HTTP 层的语义区分（T-5 / 提示词§5 第 13 项）
    // ------------------------------------------------------------------

    @Test
    @DisplayName("未认证：401 + 40101 + 统一文案'凭证无效'，不解释失败原因")
    void unauthenticated_returns40101() throws Exception {
        MvcResult result = mockMvc.perform(get("/api/v1/_probe/unauthenticated"))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value(40101))
                .andExpect(jsonPath("$.message").value("凭证无效"))
                .andExpect(jsonPath("$.data").doesNotExist())
                .andExpect(jsonPath("$.requestId").isNotEmpty())
                .andReturn();

        assertThat(result.getResponse().getContentAsString())
                .doesNotContain("过期", "签名", "kid", "令牌", "UnauthenticatedException");
    }

    @Test
    @DisplayName("认证组件未装配：503 + 50301，绝不降级为 401")
    void identityUnavailable_returns50301() throws Exception {
        mockMvc.perform(get("/api/v1/_probe/identity-unavailable"))
                .andExpect(status().isServiceUnavailable())
                .andExpect(jsonPath("$.code").value(50301))
                .andExpect(jsonPath("$.message").value("服务暂时不可用，请稍后重试"))
                .andExpect(jsonPath("$.data").doesNotExist());
    }

    @Test
    @DisplayName("并发 refresh 冲突：409 + 40901（不是 401，客户端应串行重试）")
    void concurrentRefresh_returns40901() throws Exception {
        mockMvc.perform(get("/api/v1/_probe/concurrent-refresh"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value(40901))
                .andExpect(jsonPath("$.message").value("刷新冲突，请重试"));
    }

    @Test
    @DisplayName("账号停用：422 + 42202（不是 403，登录阶段尚未认证）")
    void accountDisabled_returns42202() throws Exception {
        mockMvc.perform(get("/api/v1/_probe/account-disabled"))
                .andExpect(status().isUnprocessableEntity())
                .andExpect(jsonPath("$.code").value(42202))
                .andExpect(jsonPath("$.message").value("账号已停用，请联系管理员"));
    }

    @Test
    @DisplayName("档案不存在：404 + 40402（E.2-D1 U-5；不是 401，身份有效只是未建档）")
    void profileNotFound_returns40402() throws Exception {
        mockMvc.perform(get("/api/v1/_probe/profile-not-found"))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value(40402))
                .andExpect(jsonPath("$.message").value("个人资料不存在"));
    }

    // ------------------------------------------------------------------
    // 测试探针：仅存在于测试期，不参与生产组件扫描
    // ------------------------------------------------------------------

    /** 校验用请求体。 */
    public record ProbeRequest(
            @NotBlank(message = "name 不能为空") String name,
            @Min(value = 1, message = "age 必须大于 0") int age) {
    }

    /** 仅用于触发异常路径的探针控制器。 */
    @RestController
    @RequestMapping("/api/v1/_probe")
    public static class ProbeController {

        @PostMapping("/validate")
        public ApiResponse<Void> validate(@Valid @RequestBody ProbeRequest request) {
            return ApiResponse.ok("probe");
        }

        @GetMapping("/int/{value}")
        public ApiResponse<Void> intPath(@PathVariable int value) {
            return ApiResponse.ok("probe");
        }

        @GetMapping("/business")
        public ApiResponse<Void> business() {
            throw new BusinessException(ApiErrorCode.BUSINESS_ERROR, "名额已满");
        }

        /** E.10-C / N-8：容量专用码 42211 的映射探针。 */
        @GetMapping("/version-limit")
        public ApiResponse<Void> versionLimit() {
            throw new BusinessException(ApiErrorCode.APPLICATION_VERSION_LIMIT_REACHED,
                    ApiErrorCode.APPLICATION_VERSION_LIMIT_REACHED.defaultMessage());
        }

        @GetMapping("/boom")
        public ApiResponse<Void> boom() {
            throw new IllegalStateException(SECRET_MARKER);
        }

        @GetMapping("/unauthenticated")
        public ApiResponse<Void> unauthenticated() {
            throw new com.jobpilot.auth.identity.UnauthenticatedException();
        }

        @GetMapping("/identity-unavailable")
        public ApiResponse<Void> identityUnavailable() {
            throw new com.jobpilot.user.service.IdentityUnavailableException("认证组件未配置");
        }

        @GetMapping("/concurrent-refresh")
        public ApiResponse<Void> concurrentRefresh() {
            throw new BusinessException(ApiErrorCode.CONCURRENT_REFRESH, null);
        }

        @GetMapping("/account-disabled")
        public ApiResponse<Void> accountDisabled() {
            throw new BusinessException(ApiErrorCode.ACCOUNT_DISABLED, null);
        }

        @GetMapping("/profile-not-found")
        public ApiResponse<Void> profileNotFound() {
            throw new com.jobpilot.user.service.UserProfileService.ProfileNotFoundException(1L);
        }
    }
}
