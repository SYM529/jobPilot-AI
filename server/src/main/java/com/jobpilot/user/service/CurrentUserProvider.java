package com.jobpilot.user.service;

/**
 * 当前用户身份解析边界（E.2-B4 定义，E.2-C2-a 接入真实实现）。
 *
 * <p><b>为什么不从请求里取 userId</b>：客户端可以任意伪造该字段。E.2-A 的
 * {@code RequestIdFilter} 也明确"请求 ID 不是身份凭证"。把请求体/请求头/查询参数里的
 * {@code userId} 当身份，等于让调用方自选身份。
 *
 * <p><b>当前实现</b>：{@link com.jobpilot.auth.identity.SecurityContextCurrentUserProvider}
 * —— 只从 {@code SecurityContext} 的认证主体取 {@code userId}，而该主体只能由
 * {@code JwtAuthenticationFilter} 用<b>已验证签名</b>的 access token 写入。
 *
 * <p><b>两种失败必须区分</b>（见实现类的表格）：
 * <ul>
 *   <li>{@link IdentityUnavailableException} ⇒ 503：认证能力未装配（服务端问题）；</li>
 *   <li>{@code UnauthenticatedException} ⇒ 401：能力就绪但本次请求无有效凭证（调用方问题）。</li>
 * </ul>
 */
public interface CurrentUserProvider {

    /**
     * 获取当前请求的可信用户 ID。
     *
     * @return 用户主键（有符号 BIGINT，正整数）
     * @throws IdentityUnavailableException 认证能力未装配（缺签名密钥）
     * @throws com.jobpilot.auth.identity.UnauthenticatedException 请求未通过认证
     */
    long requireCurrentUserId();
}
