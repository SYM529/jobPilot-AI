package com.jobpilot.ai.credential;

import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * 用户自带模型密钥（BYOK）配置（E.24-A）。
 *
 * <p>环境变量：
 * <pre>
 * APP_AI_BYOK_ENABLED=true
 * APP_AI_CRED_KEK_ACTIVE_KID=c1
 * APP_AI_CRED_KEK_KEYS=c1:&lt;base64 32B&gt;,c2:&lt;base64 32B&gt;
 * APP_AI_ALLOW_OPERATOR_KEY=false        # 平台密钥兜底，仅演示
 * APP_AI_CRED_TEST_RATE_LIMIT=5          # 连接测试每分钟上限
 * APP_AI_CRED_ALLOW_HTTP=false           # 仅本地开发允许 http 基地址
 * </pre>
 *
 * <p><b>fail-closed</b>：{@code enabled=true} 且 KEK 缺失或非法 ⇒ 启动失败，
 * 不允许"带着不可用加密能力运行"。{@code enabled=false} 时 KEK 可缺省，
 * 对外接口一律返回"功能未启用"。
 *
 * <p>密钥本身<b>不入库、不入仓、不入日志</b>；本类只承载注入与开关，
 * 解析与合法性校验在 {@link AiCredentialCipher#fromSpec}。
 */
@ConfigurationProperties(prefix = "app.ai.credential")
public class AiCredentialProperties {

    /** BYOK 总开关；默认关闭，未配置即得到旧行为。 */
    private boolean enabled = false;

    /** 用于加密的 KID。 */
    private String kekActiveKid;

    /** {@code kid:base64} 列表；支持多把以便轮换。 */
    private String kekKeys;

    /** 是否允许回落到平台（运维）密钥；仅演示用途，默认 false。 */
    private boolean allowOperatorKey = false;

    /** 连接测试的每分钟上限（按用户）。 */
    private int testRateLimitPerMinute = 5;

    /** 是否允许 http 基地址（仅本地开发）。 */
    private boolean allowHttp = false;

    /** 允许的模型服务商域名白名单；空 = 仅做 https + 非公网地址拒绝。 */
    private java.util.List<String> allowedHosts = new java.util.ArrayList<>();

    public boolean isEnabled() {
        return enabled;
    }

    public void setEnabled(boolean enabled) {
        this.enabled = enabled;
    }

    public String getKekActiveKid() {
        return kekActiveKid;
    }

    public void setKekActiveKid(String kekActiveKid) {
        this.kekActiveKid = kekActiveKid;
    }

    public String getKekKeys() {
        return kekKeys;
    }

    public void setKekKeys(String kekKeys) {
        this.kekKeys = kekKeys;
    }

    public boolean isAllowOperatorKey() {
        return allowOperatorKey;
    }

    public void setAllowOperatorKey(boolean allowOperatorKey) {
        this.allowOperatorKey = allowOperatorKey;
    }

    public int getTestRateLimitPerMinute() {
        return testRateLimitPerMinute;
    }

    public void setTestRateLimitPerMinute(int testRateLimitPerMinute) {
        this.testRateLimitPerMinute = testRateLimitPerMinute;
    }

    public boolean isAllowHttp() {
        return allowHttp;
    }

    public void setAllowHttp(boolean allowHttp) {
        this.allowHttp = allowHttp;
    }

    public java.util.List<String> getAllowedHosts() {
        return allowedHosts;
    }

    public void setAllowedHosts(java.util.List<String> allowedHosts) {
        this.allowedHosts = allowedHosts == null ? new java.util.ArrayList<>() : allowedHosts;
    }
}
