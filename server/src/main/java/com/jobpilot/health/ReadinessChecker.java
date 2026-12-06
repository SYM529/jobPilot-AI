package com.jobpilot.health;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

import com.jobpilot.resume.config.AiServiceProperties;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * 就绪检查（{@code GET /api/v1/ready}）。
 *
 * <p><b>只报告真实结果</b>：数据库探活 {@code SELECT 1}，AI 服务探活
 * {@code GET {baseUrl}/api/v1/health} 并校验 {@code data.status=UP}。
 * 任一依赖不可用即 {@code NOT_READY}，不返回虚假的 READY。
 *
 * <p><b>不泄露敏感信息</b>：对外 detail 只给通用原因（如"数据库连接失败"），
 * 异常类名与堆栈只写服务端日志；不记录连接串、口令或 AI 密钥。
 */
@Component
public class ReadinessChecker {

    private static final Logger log = LoggerFactory.getLogger(ReadinessChecker.class);

    private static final Duration CONNECT_TIMEOUT = Duration.ofSeconds(3);

    private static final Duration REQUEST_TIMEOUT = Duration.ofSeconds(3);

    private final ObjectProvider<JdbcTemplate> jdbcTemplateProvider;

    private final AiServiceProperties aiProperties;

    private final JsonMapper jsonMapper = JsonMapper.builder().build();

    private final HttpClient httpClient;

    public ReadinessChecker(
            ObjectProvider<JdbcTemplate> jdbcTemplateProvider,
            AiServiceProperties aiProperties) {
        this.jdbcTemplateProvider = jdbcTemplateProvider;
        this.aiProperties = aiProperties;
        this.httpClient = HttpClient.newBuilder()
                .connectTimeout(CONNECT_TIMEOUT)
                .build();
    }

    public ReadinessReport check() {
        List<DependencyCheck> checks = new ArrayList<>();
        checks.add(checkDatabase());
        checks.add(checkAi());
        boolean ready = checks.stream().allMatch(item -> STATUS_UP.equals(item.status()));
        return new ReadinessReport(ready, Instant.now().toString(), List.copyOf(checks));
    }

    private DependencyCheck checkDatabase() {
        JdbcTemplate jdbc = jdbcTemplateProvider.getIfAvailable();
        if (jdbc == null) {
            return new DependencyCheck("database", STATUS_DOWN, "数据库未配置");
        }
        try {
            Integer probe = jdbc.queryForObject("SELECT 1", Integer.class);
            if (probe != null && probe == 1) {
                return new DependencyCheck("database", STATUS_UP, null);
            }
            return new DependencyCheck("database", STATUS_DOWN, "数据库探活返回异常");
        } catch (RuntimeException ex) {
            log.warn("readiness database check failed: {}", ex.getClass().getSimpleName());
            return new DependencyCheck("database", STATUS_DOWN, "数据库连接失败");
        }
    }

    private DependencyCheck checkAi() {
        if (!aiProperties.isEnabled()) {
            return new DependencyCheck("ai", STATUS_DOWN, "AI 服务已禁用");
        }
        String baseUrl = aiProperties.getBaseUrl();
        if (baseUrl == null || baseUrl.isBlank()) {
            return new DependencyCheck("ai", STATUS_DOWN, "AI 服务地址未配置");
        }
        String healthUrl = (baseUrl.endsWith("/")
                ? baseUrl.substring(0, baseUrl.length() - 1)
                : baseUrl) + "/api/v1/health";
        try {
            HttpRequest request = HttpRequest.newBuilder(URI.create(healthUrl))
                    .timeout(REQUEST_TIMEOUT)
                    .header("Accept", "application/json")
                    .GET()
                    .build();
            HttpResponse<String> response =
                    httpClient.send(request, HttpResponse.BodyHandlers.ofString());
            if (response.statusCode() != 200) {
                log.warn("readiness ai check failed: http={}", response.statusCode());
                return new DependencyCheck("ai", STATUS_DOWN, "AI 服务返回非 200");
            }
            JsonNode root = jsonMapper.readTree(response.body());
            // AI 服务真实响应为 {"status":"ok","service":"jobpilot-ai",...}
            String status = root.path("status").asText("");
            if (!"ok".equalsIgnoreCase(status) && !STATUS_UP.equalsIgnoreCase(status)) {
                log.warn("readiness ai check failed: status={}", status);
                return new DependencyCheck("ai", STATUS_DOWN, "AI 服务状态异常");
            }
            return new DependencyCheck("ai", STATUS_UP, null);
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            log.warn("readiness ai check interrupted");
            return new DependencyCheck("ai", STATUS_DOWN, "AI 服务探活被中断");
        } catch (Exception ex) {
            log.warn("readiness ai check failed: {}", ex.getClass().getSimpleName());
            return new DependencyCheck("ai", STATUS_DOWN, "AI 服务不可达");
        }
    }

    public static final String STATUS_UP = "UP";

    public static final String STATUS_DOWN = "DOWN";

    /** 单个依赖检查结果（detail 为空表示正常）。 */
    public record DependencyCheck(String name, String status, String detail) {
    }

    /** 就绪报告：ready 为 true 当且仅当所有依赖均 UP。 */
    public record ReadinessReport(boolean ready, String checkedAt, List<DependencyCheck> checks) {
    }
}
