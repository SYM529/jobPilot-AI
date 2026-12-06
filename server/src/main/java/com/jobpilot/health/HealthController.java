package com.jobpilot.health;

import java.time.Instant;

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
 * 后端健康检查（E.2-A1）。
 *
 * <p><b>边界</b>：
 * <ul>
 *   <li>不连接数据库、不调用 AI 服务、不依赖 Docker；</li>
 *   <li>只反映当前进程能否处理请求（liveness），<b>不</b>代表依赖可用；</li>
 *   <li>与 Actuator 的关系：{@code /actuator/health} 仍由 Spring Boot 管理，
 *       其可能包含数据源等指标；本接口与之**互不替代**，也不修改其配置。</li>
 * </ul>
 *
 * <p><b>关于 {@code /ready}</b>：本阶段没有可如实判定的依赖就绪条件，
 * 因此明确返回 {@code 501 NOT_IMPLEMENTED}，而**不是**返回虚假的 {@code READY}。
 */
@RestController
@RequestMapping(ApiConstants.API_V1)
public class HealthController {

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
     * 就绪检查占位。
     *
     * <p>当前无法在不虚报的前提下判定依赖就绪，故显式拒绝（501）。
     * 待数据库与 AI 服务的就绪探针落地后，再改为真实判定。
     */
    @GetMapping("/ready")
    public ResponseEntity<ApiResponse<Void>> ready(HttpServletRequest request) {
        String requestId = RequestIdFilter.currentRequestId(request);
        return ResponseEntity.status(ApiErrorCode.NOT_IMPLEMENTED.httpStatus())
                .body(ApiResponse.error(
                        ApiErrorCode.NOT_IMPLEMENTED,
                        "就绪检查尚未实现：本阶段不判定数据库或 AI 服务状态",
                        requestId));
    }
}
