package com.jobpilot.auth.identity;

import java.io.IOException;
import java.util.List;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpHeaders;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.filter.OncePerRequestFilter;

import com.jobpilot.auth.token.InvalidTokenException;
import com.jobpilot.auth.token.JwtCodec;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

/**
 * Access token 解析过滤器（E.2-C2-a）。
 *
 * <p><b>职责边界</b>：只做"解析并填充 {@code SecurityContext}"，<b>不做授权判断</b>。
 * <ul>
 *   <li>令牌合法 → 写入 {@code Authentication}（principal = {@code Long userId}）；</li>
 *   <li>令牌缺失/无效 → <b>保持匿名并继续</b>，不在这里返回 401。</li>
 * </ul>
 *
 * <p><b>为什么不在过滤器里返回 401</b>：是否要求认证是<b>端点</b>的属性，不是过滤器的。
 * 若过滤器见到坏令牌就 401，那么将来若存在允许匿名的端点（如公开职位列表），
 * 带了过期令牌的浏览器会被莫名拒绝。因此判定权交给
 * {@link com.jobpilot.user.service.CurrentUserProvider}——它在需要身份时抛 401。
 *
 * <p><b>为什么必须手工清空 {@code SecurityContext}</b>：本应用<b>没有</b>引入
 * {@code spring-security-web}，因此没有 {@code SecurityContextPersistenceFilter} 帮忙清理。
 * 线程池复用线程时，残留的 {@code Authentication} 会让下一个请求"继承"上一个用户的身份——
 * 这是最危险的一类越权。因此 {@code finally} 里必须 clear。
 *
 * <p><b>本类当前未注册为 Servlet Filter Bean</b>：尚无受保护端点，注册后会让
 * {@code /api/v1/health} 也要求认证。待 C2-b 引入受保护端点时再与路由一同启用。
 */
public class JwtAuthenticationFilter extends OncePerRequestFilter {

    private static final Logger log = LoggerFactory.getLogger(JwtAuthenticationFilter.class);

    private static final String BEARER_PREFIX = "Bearer ";

    private final JwtCodec jwtCodec;

    public JwtAuthenticationFilter(JwtCodec jwtCodec) {
        this.jwtCodec = jwtCodec;
    }

    @Override
    protected void doFilterInternal(
            HttpServletRequest request, HttpServletResponse response, FilterChain filterChain)
            throws ServletException, IOException {
        try {
            authenticateIfPresent(request);
            filterChain.doFilter(request, response);
        } finally {
            // 必须在 finally：异常路径同样要清理，否则身份会泄漏到复用的线程上
            SecurityContextHolder.clearContext();
        }
    }

    private void authenticateIfPresent(HttpServletRequest request) {
        String header = request.getHeader(HttpHeaders.AUTHORIZATION);
        if (header == null || !header.startsWith(BEARER_PREFIX)) {
            return;
        }
        String token = header.substring(BEARER_PREFIX.length()).trim();
        if (token.isEmpty()) {
            return;
        }
        try {
            long userId = jwtCodec.verify(token);
            UsernamePasswordAuthenticationToken authentication =
                    UsernamePasswordAuthenticationToken.authenticated(userId, null, List.of());
            SecurityContextHolder.getContext().setAuthentication(authentication);
        } catch (InvalidTokenException ex) {
            // 只记录原因，绝不记录令牌本身
            log.debug("access token 被拒绝：reason={}", ex.reason());
            SecurityContextHolder.clearContext();
        }
    }
}
