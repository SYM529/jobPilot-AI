package com.jobpilot.approval.web;

import java.io.IOException;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

import org.springframework.web.filter.OncePerRequestFilter;

/**
 * 审批路径可靠性标注头（E.6-C1，修复 E.6-C 最终审计项 4 错误响应 FAIL）。
 *
 * <p><b>为什么用响应头而不是改响应体</b>：审批的可靠性状态属于**传输级元信息**，
 * 必须覆盖成功与错误两类响应——包括全局异常处理器（{@code ApiResponse} 错误包络）
 * 与认证失败（401）生成的响应。改全局 {@code ApiResponse} 契约会波及所有模块；
 * 改错误消息会破坏既有错误码/文案稳定性。响应头是唯一"不改契约、全覆盖"的落点。
 *
 * <p><b>头语义（随 {@code app.persistence.mode} 变化）</b>：
 * <ul>
 *   <li>memory：{@code X-JobPilot-Approval-Persistence: in_memory} /
 *       {@code X-JobPilot-Approval-Reliable: false}——审批记录未持久化；</li>
 *   <li>jdbc：{@code X-JobPilot-Approval-Persistence: database} /
 *       {@code X-JobPilot-Approval-Reliable: true}——审批记录已落库。</li>
 * </ul>
 * 两种模式都不改变"批准 ≠ 已投递"。
 *
 * <p><b>覆盖范围</b>：仅审批相关路径（{@code /api/v1/approvals/**} 与
 * {@code /api/v1/applications/{id}/approvals}），其余请求原样放行、不加头。
 * 头在 {@code chain.doFilter} 之前设置，因此对后续任何写出（含异常处理器、
 * 安全过滤器生成的 401/403）都生效。
 *
 * <p><b>注册顺序</b>：必须早于认证/安全过滤器（见 {@code ApprovalConfiguration}
 * 的 {@code HIGHEST_PRECEDENCE}），否则 401 等安全响应不会被覆盖。
 */
public class ApprovalReliabilityHeaderFilter extends OncePerRequestFilter
        implements org.springframework.core.Ordered {

    /** 持久化状态头：审批记录的承载方式。 */
    public static final String HEADER_PERSISTENCE = "X-JobPilot-Approval-Persistence";

    /** 可靠性头：审批记录是否已持久化。 */
    public static final String HEADER_RELIABLE = "X-JobPilot-Approval-Reliable";

    public static final String PERSISTENCE_IN_MEMORY = "in_memory";

    public static final String PERSISTENCE_DATABASE = "database";

    public static final String RELIABLE_FALSE = "false";

    public static final String RELIABLE_TRUE = "true";

    private final boolean jdbc;

    /** 默认内存模式（测试与最小装配使用）。 */
    public ApprovalReliabilityHeaderFilter() {
        this(false);
    }

    public ApprovalReliabilityHeaderFilter(boolean jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    protected void doFilterInternal(
            HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        if (isApprovalPath(request.getRequestURI())) {
            // 在链路之前设置：即使后续抛出异常、由全局处理器写出错误体，
            // 头依然随该响应返回（响应头在 commit 前均可设置）
            response.setHeader(HEADER_PERSISTENCE,
                    jdbc ? PERSISTENCE_DATABASE : PERSISTENCE_IN_MEMORY);
            response.setHeader(HEADER_RELIABLE, jdbc ? RELIABLE_TRUE : RELIABLE_FALSE);
        }
        chain.doFilter(request, response);
    }

    @Override
    public int getOrder() {
        // 必须早于认证/安全过滤器：否则 401 等安全响应已写出，头来不及附加
        return org.springframework.core.Ordered.HIGHEST_PRECEDENCE;
    }

    /**
     * 是否为审批相关路径。
     *
     * <p>两种形态：{@code /api/v1/approvals}（+ 子路径），
     * {@code /api/v1/applications/{id}/approvals}。不做模糊匹配，
     * 避免给其他模块响应错误地打上审批可靠性标签。
     */
    static boolean isApprovalPath(String uri) {
        if (uri == null) {
            return false;
        }
        if (uri.equals("/api/v1/approvals") || uri.startsWith("/api/v1/approvals/")) {
            return true;
        }
        return uri.startsWith("/api/v1/applications/") && uri.endsWith("/approvals");
    }
}
