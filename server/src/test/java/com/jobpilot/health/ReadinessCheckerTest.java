package com.jobpilot.health;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;

import com.sun.net.httpserver.HttpServer;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.jdbc.core.JdbcTemplate;

import com.jobpilot.resume.config.AiServiceProperties;


/**
 * 就绪检查单元测试：数据库与 AI 探活都必须真实执行，失败即 NOT_READY。
 *
 * <p>AI 用 JDK 内置 {@link HttpServer} 模拟，不依赖外部网络；数据库用 Mockito
 * 注入 {@link JdbcTemplate}，覆盖成功与抛错两条路径。
 */
class ReadinessCheckerTest {

    private HttpServer aiServer;

    @AfterEach
    void stopServer() {
        if (aiServer != null) {
            aiServer.stop(0);
            aiServer = null;
        }
    }

    @Test
    @DisplayName("数据库 SELECT 1 成功且 AI 返回 UP：READY")
    void readyWhenAllDependenciesUp() throws Exception {
        JdbcTemplate jdbc = mock(JdbcTemplate.class);
        when(jdbc.queryForObject("SELECT 1", Integer.class)).thenReturn(1);
        ReadinessChecker checker = newChecker(jdbc, startAi(200, "{\"status\":\"ok\",\"service\":\"jobpilot-ai\"}"));

        ReadinessChecker.ReadinessReport report = checker.check();

        assertThat(report.ready()).isTrue();
        assertThat(report.checks()).extracting(ReadinessChecker.DependencyCheck::status)
                .containsExactly("UP", "UP");
    }

    @Test
    @DisplayName("数据库探活抛异常：NOT_READY，database=DOWN")
    void notReadyWhenDatabaseFails() throws Exception {
        JdbcTemplate jdbc = mock(JdbcTemplate.class);
        when(jdbc.queryForObject("SELECT 1", Integer.class))
                .thenThrow(new IllegalStateException("db down"));
        ReadinessChecker checker = newChecker(jdbc, startAi(200, "{\"status\":\"ok\",\"service\":\"jobpilot-ai\"}"));

        ReadinessChecker.ReadinessReport report = checker.check();

        assertThat(report.ready()).isFalse();
        assertThat(report.checks().get(0).name()).isEqualTo("database");
        assertThat(report.checks().get(0).status()).isEqualTo("DOWN");
        assertThat(report.checks().get(0).detail()).isEqualTo("数据库连接失败");
    }

    @Test
    @DisplayName("AI 返回 DOWN：NOT_READY，ai=DOWN")
    void notReadyWhenAiStatusDown() throws Exception {
        JdbcTemplate jdbc = mock(JdbcTemplate.class);
        when(jdbc.queryForObject("SELECT 1", Integer.class)).thenReturn(1);
        ReadinessChecker checker =
                newChecker(jdbc, startAi(200, "{\"status\":\"down\",\"service\":\"jobpilot-ai\"}"));

        ReadinessChecker.ReadinessReport report = checker.check();

        assertThat(report.ready()).isFalse();
        assertThat(report.checks().get(1).name()).isEqualTo("ai");
        assertThat(report.checks().get(1).status()).isEqualTo("DOWN");
        assertThat(report.checks().get(1).detail()).isEqualTo("AI 服务状态异常");
    }

    @Test
    @DisplayName("AI 返回非 200：NOT_READY，ai=DOWN")
    void notReadyWhenAiHttpError() throws Exception {
        JdbcTemplate jdbc = mock(JdbcTemplate.class);
        when(jdbc.queryForObject("SELECT 1", Integer.class)).thenReturn(1);
        ReadinessChecker checker = newChecker(jdbc, startAi(500, "{\"code\":500,\"message\":\"boom\"}"));

        ReadinessChecker.ReadinessReport report = checker.check();

        assertThat(report.ready()).isFalse();
        assertThat(report.checks().get(1).detail()).isEqualTo("AI 服务返回非 200");
    }

    private ReadinessChecker newChecker(JdbcTemplate jdbc, int aiPort) {
        @SuppressWarnings("unchecked")
        ObjectProvider<JdbcTemplate> provider = mock(ObjectProvider.class);
        when(provider.getIfAvailable()).thenReturn(jdbc);
        AiServiceProperties properties = new AiServiceProperties();
        properties.setBaseUrl("http://127.0.0.1:" + aiPort);
        return new ReadinessChecker(provider, properties);
    }

    private int startAi(int status, String body) throws IOException {
        aiServer = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        byte[] payload = body.getBytes(StandardCharsets.UTF_8);
        aiServer.createContext("/api/v1/health", exchange -> {
            exchange.getResponseHeaders().add("Content-Type", "application/json");
            exchange.sendResponseHeaders(status, payload.length);
            exchange.getResponseBody().write(payload);
            exchange.close();
        });
        aiServer.start();
        return aiServer.getAddress().getPort();
    }
}
