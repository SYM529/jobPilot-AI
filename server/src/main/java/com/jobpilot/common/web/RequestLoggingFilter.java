package com.jobpilot.common.web;

import java.io.IOException;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

/**
 * API 请求访问日志（P2-2，结构化字段）。
 *
 * <p><b>为什么需要它</b>：Nginx 访问日志只看到代理视角；应用内每条 {@code /api/**}
 * 请求记录 method / path / status / 耗时（毫秒），并在 ECS JSON 日志中作为独立字段输出；
 * 配合 {@link RequestIdFilter} 写入 MDC 的 {@code requestId}，可把「前端报错 requestId →
 * Nginx access log → 应用日志 → 异常栈」串成同一条链路。
 *
 * <p><b>安全</b>：只记录路径，不记录查询串、请求体、响应体与任何凭据；只覆盖
 * {@code /api/} 前缀（探针/静态资源/actuator 不刷屏）。本过滤器写在最外层之后
 * （{@code RequestIdFilter} 为 HIGHEST_PRECEDENCE，本类 +10），因此日志行天然带
 * {@code requestId} MDC。
 */
@Component
@Order(Ordered.HIGHEST_PRECEDENCE + 10)
public class RequestLoggingFilter extends OncePerRequestFilter {

    private static final Logger log = LoggerFactory.getLogger(RequestLoggingFilter.class);

    @Override
    protected boolean shouldNotFilter(HttpServletRequest request) {
        return !request.getRequestURI().startsWith("/api/");
    }

    @Override
    protected void doFilterInternal(
            HttpServletRequest request, HttpServletResponse response, FilterChain filterChain)
            throws ServletException, IOException {
        long startNanos = System.nanoTime();
        boolean failed = false;
        try {
            filterChain.doFilter(request, response);
        } catch (IOException | ServletException | RuntimeException | Error ex) {
            failed = true;
            throw ex;
        } finally {
            long durationMs = (System.nanoTime() - startNanos) / 1_000_000L;
            int status = failed ? 500 : response.getStatus();
            log.atInfo()
                    .addKeyValue("http.method", request.getMethod())
                    .addKeyValue("http.path", request.getRequestURI())
                    .addKeyValue("http.status", status)
                    .addKeyValue("event.duration_ms", durationMs)
                    .log("http_request {} {} {} {}ms",
                            request.getMethod(), request.getRequestURI(), status, durationMs);
        }
    }
}
