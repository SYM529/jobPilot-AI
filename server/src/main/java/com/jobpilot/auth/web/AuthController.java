package com.jobpilot.auth.web;

import org.springframework.beans.factory.ObjectProvider;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import com.jobpilot.auth.login.AuthService;
import com.jobpilot.auth.login.LoginAttemptLimiter;
import com.jobpilot.auth.login.LoginResult;
import com.jobpilot.auth.config.AuthProperties;
import com.jobpilot.common.api.ApiErrorCode;
import com.jobpilot.common.api.ApiResponse;
import com.jobpilot.common.exception.BusinessException;
import com.jobpilot.common.web.RequestIdFilter;
import com.jobpilot.user.domain.Emails;
import com.jobpilot.user.service.CurrentUserProvider;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.validation.Valid;

/**
 * 认证 HTTP 端点（E.2-C2-c，依据 {@code E.2-C1-endpoint-contract.md}）。
 *
 * <p>本类是<b>薄委托层</b>：密码验证、令牌签发、轮换事务全部在服务层
 * （{@link AuthService} / {@code SessionService}），这里只做：
 * 请求校验 → CSRF 检查 → cookie 读写 → 状态码选择 → 统一包络组装。
 * 不直接操作 JDBC、不返回密码哈希 / refresh 摘要 / 内部密钥、不返回虚假成功。
 *
 * <p><b>cookie Secure</b>（E.2-C2-c1 C3）：由 {@code app.auth.cookie.secure} 配置决定，
 * 默认 {@code true}（fail-closed）；本地 http 开发须显式关闭。其余属性为契约固定值。
 *
 * <p><b>条件装配（E.2-C4 修正，E.2-C5 再修正）</b>：本控制器<b>无条件注册</b>——
 * C4 曾让端点随 {@code primary-kid} 缺失而保持未注册，结果认证未配置时请求得到
 * <b>404</b>，违反契约"认证不可用 ⇒ 503 50301"。C5 修复：路由恒在，
 * {@link AuthService} 经 {@link ObjectProvider} 解析，缺失时抛
 * {@link ApiErrorCode#DEPENDENCY_UNAVAILABLE}（503 50301）——不创建虚假服务、
 * 不放宽密钥配置要求，契约状态码与路由可发现性同时成立。
 * A-6（MeController）与 A-1（UserController）不受此影响。
 *
 * <p><b>已实现端点</b>（契约 §8 总表）：
 * <ul>
 *   <li>A-2 {@code POST /auth/sessions} 登录（201 + jp_refresh cookie）；</li>
 *   <li>A-3 {@code POST /auth/sessions/rotations} 轮换（CSRF 头缺失 ⇒ 403 40301 且不消费令牌）；</li>
 *   <li>A-4 {@code DELETE /auth/sessions/current} 登出当前设备（幂等恒 200 + 清 cookie）；</li>
 *   <li>A-5 {@code DELETE /auth/sessions} 登出全部设备（需 access token）。</li>
 * </ul>
 * A-1 注册见 {@code UserController}（公开、无条件）；A-6 见 {@code MeController}。
 */
@RestController
@RequestMapping("/api/v1/auth")
public class AuthController {

    private final ObjectProvider<AuthService> authServiceProvider;

    private final CurrentUserProvider currentUserProvider;

    private final LoginAttemptLimiter loginAttemptLimiter;

    private final boolean secureCookie;

    public AuthController(
            ObjectProvider<AuthService> authServiceProvider,
            CurrentUserProvider currentUserProvider,
            LoginAttemptLimiter loginAttemptLimiter,
            AuthProperties authProperties) {
        this.authServiceProvider = authServiceProvider;
        this.currentUserProvider = currentUserProvider;
        this.loginAttemptLimiter = loginAttemptLimiter;
        this.secureCookie = authProperties.getCookie().isSecure();
    }

    /**
     * fail-closed 取用登录服务：认证未配置（缺 primary-kid）时端点<b>仍然注册</b>，
     * 但必须以契约规定的 503 50301 拒绝，而不是 404（路由不可见）或 500（NPE）。
     */
    private AuthService requireAuthService() {
        AuthService service = authServiceProvider.getIfAvailable();
        if (service == null) {
            throw new BusinessException(ApiErrorCode.DEPENDENCY_UNAVAILABLE, null);
        }
        return service;
    }

    /** A-2 登录：201 + access token 响应体 + refresh cookie。 */
    @PostMapping("/sessions")
    public ResponseEntity<ApiResponse<TokenResponse>> login(
            @Valid @RequestBody LoginRequest request,
            HttpServletRequest httpRequest,
            HttpServletResponse httpResponse) {
        AuthService authService = requireAuthService();

        // 应用层滑动窗口：只按失败计数，成功登录清零；达到上限直接 429
        String limiterKey = LoginAttemptLimiter.key(
                Emails.normalize(request.email()), clientIp(httpRequest));
        if (loginAttemptLimiter.isBlocked(limiterKey)) {
            throw new BusinessException(ApiErrorCode.TOO_MANY_LOGIN_ATTEMPTS, null);
        }

        LoginResult result;
        try {
            result = authService.login(request.email(), request.password());
        } catch (BusinessException ex) {
            if (ex.errorCode() == ApiErrorCode.INVALID_CREDENTIALS) {
                loginAttemptLimiter.recordFailure(limiterKey);
            }
            throw ex;
        }
        loginAttemptLimiter.reset(limiterKey);

        httpResponse.addHeader(
                HttpHeaders.SET_COOKIE, RefreshCookieWriter.issuedCookie(result.refreshToken(), secureCookie));
        return ResponseEntity.status(HttpStatus.CREATED)
                .body(ApiResponse.ok(
                        TokenResponse.bearer(
                                result.accessToken(), result.accessTokenExpiresIn(), result.rotationKey()),
                        RequestIdFilter.currentRequestId(httpRequest)));
    }

    /** A-3 轮换：CSRF 头校验 → 服务层轮换（同事务）→ 200 + 新 access token + 新 cookie。 */
    @PostMapping("/sessions/rotations")
    public ResponseEntity<ApiResponse<TokenResponse>> rotate(
            HttpServletRequest httpRequest,
            HttpServletResponse httpResponse) {
        // 契约 §3：X-Requested-With 缺失 ⇒ 403 40301，且不消费 refresh token
        String csrf = httpRequest.getHeader(RefreshCookieWriter.CSRF_HEADER);
        if (!RefreshCookieWriter.CSRF_HEADER_VALUE.equals(csrf)) {
            throw new BusinessException(ApiErrorCode.UNTRUSTED_REQUEST, null);
        }
        // E.22-A-R3e：可选 X-Rotation-Id；缺失/格式非法由服务层按无头处理
        String rotationKey = httpRequest.getHeader(
                com.jobpilot.auth.session.RotationKeyHeader.NAME);
        // 明文令牌只在 cookie → 服务层摘要这一瞬间存在
        LoginResult result = requireAuthService()
                .refresh(RefreshCookieWriter.extract(httpRequest), rotationKey);
        httpResponse.addHeader(
                HttpHeaders.SET_COOKIE, RefreshCookieWriter.issuedCookie(result.refreshToken(), secureCookie));
        return ResponseEntity.ok(ApiResponse.ok(
                TokenResponse.bearer(result.accessToken(), result.accessTokenExpiresIn()),
                RequestIdFilter.currentRequestId(httpRequest)));
    }

    /** A-4 登出当前设备：幂等恒 200（cookie 缺失 / 无记录 / 已撤销都一样）+ 清 cookie。 */
    @DeleteMapping("/sessions/current")
    public ResponseEntity<ApiResponse<Void>> logoutCurrent(
            HttpServletRequest httpRequest,
            HttpServletResponse httpResponse) {
        requireAuthService().logout(RefreshCookieWriter.extract(httpRequest));
        httpResponse.addHeader(HttpHeaders.SET_COOKIE, RefreshCookieWriter.clearedCookie(secureCookie));
        return ResponseEntity.ok(ApiResponse.ok(RequestIdFilter.currentRequestId(httpRequest)));
    }

    /** A-5 登出全部设备：必须 access token（守卫拦截器已检查），按 user_id 批量撤销。 */
    @DeleteMapping("/sessions")
    public ResponseEntity<ApiResponse<Void>> logoutAll(
            HttpServletRequest httpRequest,
            HttpServletResponse httpResponse) {
        long userId = currentUserProvider.requireCurrentUserId();
        requireAuthService().logoutAll(userId);
        httpResponse.addHeader(HttpHeaders.SET_COOKIE, RefreshCookieWriter.clearedCookie(secureCookie));
        return ResponseEntity.ok(ApiResponse.ok(RequestIdFilter.currentRequestId(httpRequest)));
    }

    /**
     * 客户端 IP：Nginx 会把真实来源写入 {@code X-Real-IP}（并覆盖客户端伪造的同名头）；
     * 直连（本地开发/测试）时回退到 socket 地址。
     */
    private static String clientIp(HttpServletRequest request) {
        String realIp = request.getHeader("X-Real-IP");
        if (realIp != null && !realIp.isBlank()) {
            return realIp;
        }
        return request.getRemoteAddr();
    }
}
