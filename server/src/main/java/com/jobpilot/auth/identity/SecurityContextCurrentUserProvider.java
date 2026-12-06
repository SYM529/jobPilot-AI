package com.jobpilot.auth.identity;

import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;

import com.jobpilot.user.service.CurrentUserProvider;
import com.jobpilot.user.service.IdentityUnavailableException;

/**
 * {@link CurrentUserProvider} 的认证适配层（E.2-C2-a）。
 *
 * <p><b>唯一的身份来源</b>：{@code SecurityContext} 中的 {@code Authentication#getPrincipal()}，
 * 而它只可能由 {@link JwtAuthenticationFilter} 用<b>已验证签名</b>的令牌写入。
 * 本类<b>不</b>读请求体、<b>不</b>读普通请求头、<b>不</b>读查询参数——
 * 从这些地方取 {@code userId} 等同于允许客户端自选身份。
 *
 * <p><b>两种失败，两个语义</b>：
 * <table border="1">
 *   <caption>失败分支</caption>
 *   <tr><th>分支</th><th>异常</th><th>HTTP</th><th>谁的问题</th></tr>
 *   <tr><td>认证组件未装配（缺签名密钥）</td><td>{@link IdentityUnavailableException}</td>
 *       <td>503</td><td>服务端</td></tr>
 *   <tr><td>组件就绪，但本次请求没有有效凭证</td><td>{@link UnauthenticatedException}</td>
 *       <td>401</td><td>调用方</td></tr>
 * </table>
 *
 * <p>把两者混为一谈的后果：返回 401 会引导客户端去登录一个根本不存在的能力；
 * 返回 503 会让"没登录"看起来像"服务挂了"。
 */
public final class SecurityContextCurrentUserProvider implements CurrentUserProvider {

    /**
     * 认证组件是否已装配。
     *
     * <p>用一个布尔而不是在这里判断 {@code JwtCodec} 是否存在：配置决策属于
     * {@code AuthConfiguration}，本类只负责"按已知状态作出正确的失败"。
     */
    private final boolean authenticationConfigured;

    public SecurityContextCurrentUserProvider(boolean authenticationConfigured) {
        this.authenticationConfigured = authenticationConfigured;
    }

    @Override
    public long requireCurrentUserId() {
        if (!authenticationConfigured) {
            // fail-closed：没有认证组件时，绝不能"当作已登录"或回落到某个默认用户
            throw new IdentityUnavailableException("认证组件未配置（缺少 JWT 签名密钥）");
        }

        Authentication authentication = SecurityContextHolder.getContext().getAuthentication();
        if (authentication == null || !authentication.isAuthenticated()) {
            throw new UnauthenticatedException();
        }

        Object principal = authentication.getPrincipal();
        if (!(principal instanceof Long userId) || userId <= 0) {
            // 正常流程不会出现；出现即是过滤器写错了 principal 类型，按未认证处理而非猜测
            throw new UnauthenticatedException();
        }
        return userId;
    }
}
