package com.jobpilot.resume.config;

import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * AI 服务（FastAPI）配置（E.3-A）。
 *
 * <p>内部服务地址，默认 {@code http://localhost:8000}（本地开发）；
 * 生产由部署环境注入。本类<b>不</b>承载任何密钥。
 */
@ConfigurationProperties(prefix = "app.ai")
public class AiServiceProperties {

    /** AI 服务基地址（不带尾部斜杠）。 */
    private String baseUrl = "http://localhost:8000";

    /** 是否启用真实解析调用；关闭时上传仍可用，但解析结果如实记为失败（extractor_disabled）。 */
    private boolean enabled = true;

    /**
     * 内部 HMAC 密钥（E.5-C：简历事实抽取调用需要可信身份）。
     *
     * <p>由环境变量注入，不入库、不进日志、不写默认值；
     * 为空时事实抽取器不会被创建（如实 {@code not_configured}），文档解析不受影响。
     */
    private String internalSecret = "";

    /** 连接超时（毫秒）。 */
    private int connectTimeoutMs = 3000;

    /** 读取超时（毫秒）——文档解析可能较慢，单独放宽。 */
    private int readTimeoutMs = 30000;

    public String getBaseUrl() {
        return baseUrl;
    }

    public void setBaseUrl(String baseUrl) {
        this.baseUrl = baseUrl;
    }

    public boolean isEnabled() {
        return enabled;
    }

    public void setEnabled(boolean enabled) {
        this.enabled = enabled;
    }

    public String getInternalSecret() {
        return internalSecret;
    }

    public void setInternalSecret(String internalSecret) {
        this.internalSecret = internalSecret == null ? "" : internalSecret.strip();
    }

    public int getConnectTimeoutMs() {
        return connectTimeoutMs;
    }

    public void setConnectTimeoutMs(int connectTimeoutMs) {
        this.connectTimeoutMs = connectTimeoutMs;
    }

    public int getReadTimeoutMs() {
        return readTimeoutMs;
    }

    public void setReadTimeoutMs(int readTimeoutMs) {
        this.readTimeoutMs = readTimeoutMs;
    }
}
