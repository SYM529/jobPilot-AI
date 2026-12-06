package com.jobpilot.health;

import java.time.Instant;
import java.util.List;

import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import com.jobpilot.common.api.ApiErrorCode;
import com.jobpilot.common.api.ApiResponse;
import com.jobpilot.common.constant.ApiConstants;
import com.jobpilot.common.web.RequestIdFilter;

import jakarta.servlet.http.HttpServletRequest;

/**
 * 后端健康检查（E.2-A1；E.24 补齐真实就绪检查）。
 *
 * <p><b>边界</b>：
 * <ul>
 *   <li>{@code /health} 只反映当前进程能否处理请求（liveness），<b>不</b>代表依赖可用；</li>
 *   <li>{@code /ready} 真实检查数据库 {@code SELECT 1} 与 AI 服务
 *       {@code /api/v1/health}；任一不可用返回 503，<b>不返回虚假 READY</b>；</li>
 *   <li>与 Actuator 的关系：{@code /actuator/health} 仍由 Spring Boot 管理，
 *       其可能包含数据源等指标；本接口与之**互不替代**，也不修改其配置。</li>
 * </ul>
 */
@RestController
@RequestMapping(ApiConstants.API_V1)
public class HealthController {

    private final ReadinessChecker readinessChecker;

    public HealthController(ReadinessChecker readinessChecker) {
        this.readinessChecker = readinessChecker;
    }

    /**
     * 存活检查。
     *
     * @return 统一结构，{@code data.status = UP}
     */
    @GetMapping("/health")
    public ApiResponse<ServiceHealth> health(HttpServletRequest request) {
        String requestId = RequestIdFilter.currentRequestId(request);
        ServiceHealth body =
                new ServiceHealth("UP", ApiConstants.SERVICE_NAME, Instant.now().toString());
        return ApiResponse.ok(body, requestId);
    }

    /**
     * 就绪检查：数据库与 AI 服务均可用才返回 200 READY。
     *
     * <p>未就绪返回 503 + 50301，message 只列出失败依赖名，具体原因留在服务端日志。
     */
    @GetMapping("/ready")
    public ResponseEntity<ApiResponse<?>> ready(HttpServletRequest request) {
        String requestId = RequestIdFilter.currentRequestId(request);
        ReadinessChecker.ReadinessReport report = readinessChecker.check();
        if (report.ready()) {
            return ResponseEntity.<ApiResponse<?>>ok(ApiResponse.ok(
                    ReadinessView.from(report), requestId));
        }
        String failed = report.checks().stream()
                .filter(item -> !ReadinessChecker.STATUS_UP.equals(item.status()))
                .map(ReadinessChecker.DependencyCheck::name)
                .reduce((left, right) -> left + ", " + right)
                .orElse("unknown");
        return ResponseEntity.status(ApiErrorCode.DEPENDENCY_UNAVAILABLE.httpStatus())
                .body(ApiResponse.error(
                        ApiErrorCode.DEPENDENCY_UNAVAILABLE,
                        "服务未就绪：依赖不可用（" + failed + "）",
                        requestId));
    }

    /** 就绪响应体。 */
    public record ReadinessView(
            String status, String checkedAt, List<ReadinessChecker.DependencyCheck> checks) {

        static ReadinessView from(ReadinessChecker.ReadinessReport report) {
            return new ReadinessView("READY", report.checkedAt(), report.checks());
        }
    }
}
