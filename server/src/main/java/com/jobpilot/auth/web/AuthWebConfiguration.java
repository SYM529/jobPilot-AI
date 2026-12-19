package com.jobpilot.auth.web;

import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.web.servlet.FilterRegistrationBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.Ordered;
import org.springframework.web.servlet.config.annotation.InterceptorRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;

import com.jobpilot.auth.identity.JwtAuthenticationFilter;
import com.jobpilot.auth.token.JwtCodec;
import com.jobpilot.user.service.CurrentUserProvider;

/**
 * 认证的 Web 层装配（E.2-C2-c）：过滤器注册 + 受保护端点拦截器。
 *
 * <p><b>过滤器</b>：{@link JwtAuthenticationFilter} 只在认证已配置（存在 primary-kid）
 * 时注册，作用于 {@code /api/v1/*}——职责仍是"解析并填充 SecurityContext"，
 * <b>不做授权、不在过滤器返回 401</b>（判定权在守卫与 Provider，见 C2-a 设计）。
 * 未配置密钥时过滤器不存在 ⇒ SecurityContext 恒空 ⇒ 受保护端点经守卫得到 503。
 *
 * <p><b>拦截器</b>：{@link AuthenticationRequiredInterceptor} 显式守住受保护端点清单。
 * 用 {@link ObjectProvider} 获取 Provider：测试切片（{@code @WebMvcTest}）不加载
 * {@code AuthConfiguration} 时 Provider 为 {@code null}，拦截器走 fail-closed 的
 * 503 分支——这正是"不得因过滤器未装配而使受保护接口匿名可访问"的实现。
 *
 * <p>本配置<b>不引入</b> {@code spring-security-web} / {@code starter-security}
 * （禁止新增依赖）：安全链由「Servlet Filter（解析）+ MVC Interceptor（授权）+
 * CurrentUserProvider（身份语义）」三层构成，语义与 Security 过滤器链等价且可控。
 */
@Configuration
public class AuthWebConfiguration implements WebMvcConfigurer {

    private final ObjectProvider<CurrentUserProvider> currentUserProvider;

    public AuthWebConfiguration(ObjectProvider<CurrentUserProvider> currentUserProvider) {
        this.currentUserProvider = currentUserProvider;
    }

    @Override
    public void addInterceptors(InterceptorRegistry registry) {
        registry.addInterceptor(new AuthenticationRequiredInterceptor(currentUserProvider.getIfAvailable()))
                .addPathPatterns("/api/v1/users/me", "/api/v1/users/me/profile",
                        "/api/v1/auth/sessions", "/api/v1/resumes/**", "/api/v1/jobs/**",
                        "/api/v1/job-source/**",
                        "/api/v1/matches/**", "/api/v1/claims/**");
    }

    @Bean
    @ConditionalOnProperty(prefix = "app.auth.jwt", name = "primary-kid")
    public FilterRegistrationBean<JwtAuthenticationFilter> jwtAuthenticationFilter(JwtCodec jwtCodec) {
        FilterRegistrationBean<JwtAuthenticationFilter> registration =
                new FilterRegistrationBean<>(new JwtAuthenticationFilter(jwtCodec));
        registration.addUrlPatterns("/api/v1/*");
        registration.setName("jwtAuthenticationFilter");
        // 在业务处理链最前段解析身份；与 RequestIdFilter 的相对顺序不影响语义
        registration.setOrder(Ordered.HIGHEST_PRECEDENCE + 100);
        return registration;
    }
}
