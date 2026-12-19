package com.jobpilot.auth.web;

import org.springframework.http.HttpMethod;

import com.jobpilot.user.service.CurrentUserProvider;
import com.jobpilot.user.service.IdentityUnavailableException;

import jakarta.servlet.http.HttpServletRequest;

/**
 * 「必须认证的端点」的统一守卫（E.2-C2-c）。
 *
 * <p><b>三层 fail-closed，任何一层缺失都不会让受保护端点匿名可达</b>：
 * <ol>
 *   <li>守卫未装配（{@code currentUserProvider == null}，如测试切片不加载认证配置）
 *       ⇒ {@link IdentityUnavailableException}（503）——<b>绝不放行</b>；</li>
 *   <li>守卫已装配但认证能力未配置（缺签名密钥）⇒ Provider 抛 503；</li>
 *   <li>能力就绪但本次请求无有效凭证 ⇒ Provider 抛 {@code UnauthenticatedException}（401）。</li>
 * </ol>
 *
 * <p><b>受保护端点清单</b>（与 C1 端点契约 + E.2-D1 U-1 裁决一致，显式列出而不是"默认全拦"——
 * 新增受保护端点时必须在此登记，避免误拦公开端点）：
 * <ul>
 *   <li>{@code GET /api/v1/users/me}（A-6，access token）；</li>
 *   <li>{@code GET/PUT /api/v1/users/me/profile}（E-1/E-2，E.2-D2，access token）；</li>
 *   <li>{@code /api/v1/resumes/**}（E.3-A 简历上传/查询/编辑，全部需要 access token）。</li>
 *   <li>{@code /api/v1/jobs**}（E.3-B 职位管理，全部需要 access token）。</li>
 *   <li>{@code /api/v1/job-source/**}（P1-6 公开职位源搜索/导入，全部需要 access token）。</li>
 *   <li>{@code /api/v1/matches**}（E.4-A 匹配，全部需要 access token）。</li>
 *   <li>{@code /api/v1/claims**}（E.4-D 事实层：列表/详情/提交/确认/拒绝，全部需要 access token）。</li>
 *   <li>{@code DELETE /api/v1/auth/sessions}（A-5，access token）。
 *       注意 POST 同路径是登录（A-2，公开）——方法也是判定的一部分。</li>
 * </ul>
 *
 * <p>通过校验后，userId 写入请求属性供下游复用（身份仍以 Provider 为唯一来源）。
 */
public class AuthenticationRequiredInterceptor
        implements org.springframework.web.servlet.HandlerInterceptor {

    /** 通过校验后写入请求属性的 userId 键。 */
    public static final String ATTR_USER_ID = "jobpilot.auth.userId";

    private final CurrentUserProvider currentUserProvider;

    /**
     * @param currentUserProvider 生产 Provider；测试切片未装配认证配置时可为 {@code null}（走 503 分支）
     */
    public AuthenticationRequiredInterceptor(CurrentUserProvider currentUserProvider) {
        this.currentUserProvider = currentUserProvider;
    }

    @Override
    public boolean preHandle(
            HttpServletRequest request,
            jakarta.servlet.http.HttpServletResponse response,
            Object handler) {
        if (!requiresAuthentication(request)) {
            return true;
        }
        if (currentUserProvider == null) {
            // fail-closed：守卫没拿到 Provider = 认证基础设施不在场，绝不当作匿名放行
            throw new IdentityUnavailableException("认证组件未配置（缺少 JWT 签名密钥）");
        }
        long userId = currentUserProvider.requireCurrentUserId();
        request.setAttribute(ATTR_USER_ID, userId);
        return true;
    }

    /** 受保护端点判定（路径 + 方法，见类注释清单）。 */
    static boolean requiresAuthentication(HttpServletRequest request) {
        String path = request.getRequestURI();
        String method = request.getMethod();
        if ("/api/v1/users/me".equals(path)
                // E-1/E-2 档案端点（E.2-D2，U-1）：GET 与 PUT 都需要身份
                || "/api/v1/users/me/profile".equals(path)) {
            return true;
        }
        // E.3-A：简历模块全部端点受保护（列表/详情/版本/上传/编辑，无公开子路径）
        if (path.equals("/api/v1/resumes") || path.startsWith("/api/v1/resumes/")) {
            return true;
        }
        // E.3-B：职位模块全部端点受保护（无公开子路径）
        if (path.equals("/api/v1/jobs") || path.startsWith("/api/v1/jobs/")) {
            return true;
        }
        // P1-6：公开职位源搜索/导入全部端点受保护（只读外部列表也不匿名开放）
        if (path.equals("/api/v1/job-source") || path.startsWith("/api/v1/job-source/")) {
            return true;
        }
        // E.4-A：匹配模块全部端点受保护（无公开子路径）
        if (path.equals("/api/v1/matches") || path.startsWith("/api/v1/matches/")) {
            return true;
        }
        // E.4-D：事实层全部端点受保护（事实库是敏感个人数据，无公开子路径）
        if (path.equals("/api/v1/claims") || path.startsWith("/api/v1/claims/")) {
            return true;
        }
        // A-5 登出全部设备需要身份；POST 同路径是登录（A-2），公开
        return "/api/v1/auth/sessions".equals(path) && HttpMethod.DELETE.matches(method);
    }
}
