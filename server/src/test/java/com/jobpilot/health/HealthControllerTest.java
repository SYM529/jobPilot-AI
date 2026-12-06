package com.jobpilot.health;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.matchesPattern;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import static org.mockito.Mockito.when;

import java.util.List;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

/**
 * 健康检查与统一响应结构测试（E.2-A1）。
 *
 * <p><b>为什么用切片测试</b>：{@code @WebMvcTest} 只装配 Web 层，不创建数据源、
 * 不执行 {@code ApplicationRunner}，因此**不连接 MySQL**、不依赖 Docker 与外部网络。
 * 这满足"测试不得依赖 MySQL、Docker 或外部网络"的约束，也避免把
 * {@code DatabaseVersionGuard} 的启动期连库行为误当作 Web 层缺陷。
 */
@WebMvcTest(controllers = HealthController.class)
class HealthControllerTest {

    /** 合法请求 ID 形态：UUID。 */
    private static final String UUID_PATTERN =
            "^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$";

    @Autowired
    private MockMvc mockMvc;

    @MockitoBean
    private ReadinessChecker readinessChecker;

    @Test
    @DisplayName("GET /api/v1/health：返回统一成功结构，code=0 且 data.status=UP")
    void health_returnsUnifiedSuccessStructure() throws Exception {
        mockMvc.perform(get("/api/v1/health"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(0))
                .andExpect(jsonPath("$.message").value("OK"))
                .andExpect(jsonPath("$.data.status").value("UP"))
                .andExpect(jsonPath("$.data.service").value("jobpilot-server"))
                // UTC ISO-8601：以 Z 结尾，不随宿主时区漂移
                .andExpect(jsonPath("$.data.time").value(matchesPattern(".*Z$")))
                .andExpect(jsonPath("$.timestamp").value(matchesPattern(".*Z$")))
                .andExpect(jsonPath("$.requestId").isNotEmpty());
    }

    @Test
    @DisplayName("请求 ID：客户端合法值被采用，并在响应头与响应体保持一致")
    void requestId_validClientValueIsEchoed() throws Exception {
        String clientRequestId = "req-abc-123";

        MvcResult result = mockMvc.perform(
                        get("/api/v1/health").header("X-Request-Id", clientRequestId))
                .andExpect(status().isOk())
                .andExpect(header().string("X-Request-Id", clientRequestId))
                .andExpect(jsonPath("$.requestId").value(clientRequestId))
                .andReturn();

        assertThat(result.getResponse().getContentAsString()).contains(clientRequestId);
    }

    @Test
    @DisplayName("请求 ID：缺失时由服务端生成 UUID，且响应头与响应体一致")
    void requestId_generatedWhenMissing() throws Exception {
        MvcResult result = mockMvc.perform(get("/api/v1/health"))
                .andExpect(status().isOk())
                .andExpect(header().string("X-Request-Id", matchesPattern(UUID_PATTERN)))
                .andReturn();

        String generated = result.getResponse().getHeader("X-Request-Id");
        assertThat(generated).matches(UUID_PATTERN);
        assertThat(result.getResponse().getContentAsString()).contains(generated);
    }

    @Test
    @DisplayName("请求 ID：超长值（65 字符）被拒绝，改由服务端生成")
    void requestId_generatedWhenTooLong() throws Exception {
        String tooLong = "a".repeat(65);

        MvcResult result = mockMvc.perform(
                        get("/api/v1/health").header("X-Request-Id", tooLong))
                .andExpect(status().isOk())
                .andExpect(header().string("X-Request-Id", matchesPattern(UUID_PATTERN)))
                .andReturn();

        assertThat(result.getResponse().getHeader("X-Request-Id")).isNotEqualTo(tooLong);
    }

    @Test
    @DisplayName("请求 ID：含空白/非法字符时被拒绝，改由服务端生成")
    void requestId_generatedWhenIllegalCharacters() throws Exception {
        String illegal = "bad id!";

        MvcResult result = mockMvc.perform(
                        get("/api/v1/health").header("X-Request-Id", illegal))
                .andExpect(status().isOk())
                .andExpect(header().string("X-Request-Id", matchesPattern(UUID_PATTERN)))
                .andReturn();

        assertThat(result.getResponse().getHeader("X-Request-Id")).isNotEqualTo(illegal);
    }

    @Test
    @DisplayName("GET /api/v1/ready：依赖全部 UP 时返回 200 READY 与逐项检查")
    void ready_returnsReadyWhenDependenciesUp() throws Exception {
        when(readinessChecker.check()).thenReturn(new ReadinessChecker.ReadinessReport(
                true,
                "2026-12-06T10:00:00Z",
                List.of(
                        new ReadinessChecker.DependencyCheck("database", "UP", null),
                        new ReadinessChecker.DependencyCheck("ai", "UP", null))));

        mockMvc.perform(get("/api/v1/ready"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(0))
                .andExpect(jsonPath("$.data.status").value("READY"))
                .andExpect(jsonPath("$.data.checkedAt").value("2026-12-06T10:00:00Z"))
                .andExpect(jsonPath("$.data.checks[0].name").value("database"))
                .andExpect(jsonPath("$.data.checks[0].status").value("UP"))
                .andExpect(jsonPath("$.data.checks[1].name").value("ai"))
                .andExpect(jsonPath("$.data.checks[1].status").value("UP"))
                .andExpect(jsonPath("$.requestId").isNotEmpty());
    }

    @Test
    @DisplayName("GET /api/v1/ready：依赖不可用时 503 50301，不返回虚假 READY")
    void ready_returns503WhenDependencyDown() throws Exception {
        when(readinessChecker.check()).thenReturn(new ReadinessChecker.ReadinessReport(
                false,
                "2026-12-06T10:00:00Z",
                List.of(
                        new ReadinessChecker.DependencyCheck("database", "UP", null),
                        new ReadinessChecker.DependencyCheck("ai", "DOWN", "AI 服务不可达"))));

        mockMvc.perform(get("/api/v1/ready"))
                .andExpect(status().isServiceUnavailable())
                .andExpect(jsonPath("$.code").value(50301))
                .andExpect(jsonPath("$.message").value(matchesPattern(".*未就绪.*ai.*")))
                .andExpect(jsonPath("$.data").doesNotExist())
                .andExpect(jsonPath("$.requestId").isNotEmpty());
    }

    @Test
    @DisplayName("未知路由：返回统一结构的 404，而非空响应体")
    void unknownRoute_returnsUnified404() throws Exception {
        mockMvc.perform(get("/api/v1/definitely-not-a-route"))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value(40401))
                .andExpect(jsonPath("$.message").isNotEmpty())
                .andExpect(jsonPath("$.timestamp").value(matchesPattern(".*Z$")));
    }

    @Test
    @DisplayName("错误的 HTTP 方法：返回统一结构的 405")
    void wrongMethod_returnsUnified405() throws Exception {
        mockMvc.perform(post("/api/v1/health"))
                .andExpect(status().isMethodNotAllowed())
                .andExpect(jsonPath("$.code").value(40501))
                .andExpect(jsonPath("$.requestId").isNotEmpty());
    }
}
