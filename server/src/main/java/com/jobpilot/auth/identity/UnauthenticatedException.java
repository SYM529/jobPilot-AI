package com.jobpilot.auth.identity;

/**
 * 请求未认证（E.2-C2-a）。对应 HTTP 401 + 业务码 {@code 40101}。
 *
 * <p>与 {@code IdentityUnavailableException}（503）的区别是本章最容易被混淆的一点：
 * <ul>
 *   <li><b>本异常</b>：认证能力<b>已就绪</b>，但这个请求没带有效凭证 —— 这是<b>调用方</b>的问题，
 *       重新登录即可解决；</li>
 *   <li><b>503</b>：认证能力<b>压根没装配</b>（缺签名密钥等）—— 这是<b>服务端</b>的问题，
 *       客户端无论怎么重试都不会成功。</li>
 * </ul>
 * 把这两种情形混成一个状态码，会分别导致"用户被引导去登录一个不存在的功能"或
 * "运维看不到配置缺失"。因此它们是两个异常、两个码。
 */
public class UnauthenticatedException extends RuntimeException {

    private static final long serialVersionUID = 1L;

    public UnauthenticatedException() {
        super("请求未认证");
    }
}
