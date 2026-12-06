package com.jobpilot.auth.token;

/**
 * 令牌无效（E.2-C2-a）。对应 HTTP 401 + 业务码 {@code 40101}。
 *
 * <p><b>为什么只有一个异常类型、不细分</b>：签名错、过期、{@code kid} 未知、{@code aud} 不符……
 * 这些原因对外<b>必须是同一个响应</b>（ADR-004 §2.2：不透露失败原因，避免给攻击者调试信号）。
 * 细分只体现在 {@link #reason()} 里，供服务端日志使用。
 *
 * <p><b>消息里永远不含令牌内容</b>：异常会被日志、错误处理器、甚至 future 的监控系统消费，
 * 一旦带上令牌就等于把凭据写进日志。
 */
public class InvalidTokenException extends RuntimeException {

    private static final long serialVersionUID = 1L;

    private final String reason;

    public InvalidTokenException(String reason) {
        super("凭证无效");
        this.reason = reason;
    }

    /** 失败原因（仅服务端日志使用，不得返回给客户端）。 */
    public String reason() {
        return reason;
    }
}
