package com.jobpilot.common.web;

import java.io.IOException;
import java.util.UUID;
import java.util.regex.Pattern;

import org.slf4j.MDC;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

import com.jobpilot.common.constant.ApiConstants;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

/**
 * 请求 ID 过滤器（E.2-A1）。
 *
 * <p><b>行为</b>：
 * <ol>
 *   <li>读取客户端头 {@code X-Request-Id}；仅当它**合法**时才采用；</li>
 *   <li>缺失、空白、超长或含非法字符时，由服务端生成 UUID；</li>
 *   <li>把最终值写入：请求属性、MDC（日志上下文）、响应头；</li>
 *   <li>请求结束后清理 MDC，避免线程复用导致串号。</li>
 * </ol>
 *
 * <p><b>合法性规则</b>：长度 1~64，首字符为字母或数字，其余仅允许
 * {@code A-Z a-z 0-9 . _ : -}。拒绝空白与换行可避免日志注入。
 *
 * <p><b>安全边界</b>：请求 ID **不是**用户身份凭证，也不得被用于鉴权或租户判定；
 * 它只用于把同一请求的日志与响应关联起来。
 */
@Component
@Order(Ordered.HIGHEST_PRECEDENCE)
public class RequestIdFilter extends OncePerRequestFilter {

    /** 允许的请求 ID 形态：首字符字母/数字，其余为安全字符，总长 1~64。 */
    private static final Pattern ACCEPTABLE =
            Pattern.compile("^[A-Za-z0-9][A-Za-z0-9._:-]{0,63}$");

    @Override
    protected void doFilterInternal(
            HttpServletRequest request, HttpServletResponse response, FilterChain filterChain)
            throws ServletException, IOException {

        String requestId = resolveRequestId(request.getHeader(ApiConstants.REQUEST_ID_HEADER));

        request.setAttribute(ApiConstants.REQUEST_ID_ATTRIBUTE, requestId);
        MDC.put(ApiConstants.REQUEST_ID_MDC_KEY, requestId);
        // 无论后续是否抛异常，客户端都应拿到本次请求 ID，便于对账排查
        response.setHeader(ApiConstants.REQUEST_ID_HEADER, requestId);

        try {
            filterChain.doFilter(request, response);
        } finally {
            MDC.remove(ApiConstants.REQUEST_ID_MDC_KEY);
        }
    }

    /**
     * 解析最终生效的请求 ID。
     *
     * @param clientValue 客户端提供的头值，可为 {@code null}
     * @return 合法则原样返回；否则返回新生成的 UUID
     */
    static String resolveRequestId(String clientValue) {
        if (clientValue != null && ACCEPTABLE.matcher(clientValue).matches()) {
            return clientValue;
        }
        return UUID.randomUUID().toString();
    }

    /**
     * 判断给定值是否为可接受的请求 ID（供测试与复用）。
     */
    public static boolean isAcceptable(String candidate) {
        return candidate != null && ACCEPTABLE.matcher(candidate).matches();
    }

    /**
     * 从请求属性中读取请求 ID。
     *
     * @return 请求 ID；若过滤器未生效（理论上不应发生）则返回 {@code "unknown"}
     */
    public static String currentRequestId(HttpServletRequest request) {
        Object value = request.getAttribute(ApiConstants.REQUEST_ID_ATTRIBUTE);
        if (value instanceof String text && !text.isBlank()) {
            return text;
        }
        String fromMdc = MDC.get(ApiConstants.REQUEST_ID_MDC_KEY);
        return (fromMdc != null && !fromMdc.isBlank()) ? fromMdc : "unknown";
    }
}
