package com.jobpilot.ai.credential;

import java.util.Objects;

/**
 * 一次内部 AI 调用所需的已解析凭据（E.24-A §6.1）。
 *
 * <p>明文字段只在构造请求体的极短生命周期内存在：
 * <ul>
 *   <li>不进入任何缓存、MDC、审计记录或异常消息；</li>
 *   <li>{@code toString} 已脱敏，误打日志不会泄密；</li>
 *   <li>没有提供 setter，也不可被序列化到响应。</li>
 * </ul>
 */
public final class ResolvedCredential {

    private final String provider;

    private final String baseUrl;

    private final String model;

    private final String apiKey;

    private final boolean fromOperator;

    public ResolvedCredential(
            String provider, String baseUrl, String model, String apiKey, boolean fromOperator) {
        this.provider = Objects.requireNonNull(provider);
        this.baseUrl = Objects.requireNonNull(baseUrl);
        this.model = Objects.requireNonNull(model);
        this.apiKey = Objects.requireNonNull(apiKey);
        this.fromOperator = fromOperator;
    }

    public String provider() {
        return provider;
    }

    public String baseUrl() {
        return baseUrl;
    }

    public String model() {
        return model;
    }

    public String apiKey() {
        return apiKey;
    }

    public boolean fromOperator() {
        return fromOperator;
    }

    @Override
    public String toString() {
        return "ResolvedCredential{provider=" + provider + ", baseUrl=" + baseUrl
                + ", model=" + model + ", apiKey=<withheld>, fromOperator=" + fromOperator + "}";
    }
}
