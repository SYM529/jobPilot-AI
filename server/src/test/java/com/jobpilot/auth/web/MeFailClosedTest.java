package com.jobpilot.auth.web;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 守卫未装配时的 fail-closed 验证（E.2-C2-c）。
 *
 * <p>场景：受保护路径上<b>没有任何 CurrentUserProvider Bean</b>
 * （模拟认证基础设施完全不装配的环境，如测试切片）。此时
 * {@code AuthenticationRequiredInterceptor} 拿到 {@code null} Provider，
 * 必须<b>拒绝</b>（503 50301）而不是匿名放行——
 * 这正是"不得因为过滤器未装配而使受保护接口意外变成匿名可访问"的守卫侧证据。
 */
@WebMvcTest(controllers = MeFailClosedTest.GuardProbeController.class)
@Import(MeFailClosedTest.GuardProbeController.class)
class MeFailClosedTest {

    @Autowired
    private MockMvc mockMvc;

    /** 与 /users/me 同路径的探针端点：本测试切片刻意不提供任何认证 Bean。 */
    @RestController
    static class GuardProbeController {

        @GetMapping("/api/v1/users/me")
        public com.jobpilot.common.api.ApiResponse<Void> me() {
            // 若守卫失效（匿名放行），请求会到达这里——测试将因得到 200 而失败
            return com.jobpilot.common.api.ApiResponse.ok(null, "should-not-be-reached");
        }
    }

    @Test
    @DisplayName("守卫未装配（Provider 为 null）→ 503 50301，绝不匿名放行")
    void guardWithoutProvider_returns503_neverAnonymous() throws Exception {
        mockMvc.perform(get("/api/v1/users/me"))
                .andExpect(status().isServiceUnavailable())
                .andExpect(jsonPath("$.code").value(50301))
                .andExpect(jsonPath("$.message").value("服务暂时不可用，请稍后重试"));
    }
}
