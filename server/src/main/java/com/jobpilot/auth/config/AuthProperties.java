package com.jobpilot.auth.config;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * 认证配置（E.2-C2-a）。
 *
 * <p>配置形态（环境变量注入，<b>不入库、不入仓</b>）：
 * <pre>
 * app.auth.jwt.primary-kid=k2
 * app.auth.jwt.keys.k2=&lt;base64 的 32 字节随机密钥&gt;
 * app.auth.jwt.keys.k1=&lt;base64 的旧密钥&gt;
 * app.auth.jwt.issuer=jobpilot-api     # 可选，默认即此值
 * app.auth.jwt.audience=jobpilot-web   # 可选，默认即此值
 * </pre>
 *
 * <p><b>缺省与错误的区别（重要）</b>：
 * <ul>
 *   <li>{@code primary-kid} <b>整个缺失</b> ⇒ 视为"认证功能未启用"：应用照常启动，
 *       需要身份的接口返回 <b>503</b>。这样健康检查、公开接口在未配置认证的环境里仍可用。</li>
 *   <li>{@code primary-kid} 存在但密钥<b>非法</b>（base64 错、短于 32 字节、primary 不在表中）
 *       ⇒ <b>启动失败</b>。这是配置错误，必须立刻暴露，不能带病运行。</li>
 * </ul>
 * 这条区分避免了两种糟糕结局：一是本地起不来，二是线上带着弱密钥跑。
 */
@ConfigurationProperties(prefix = "app.auth")
public class AuthProperties {

    private final Jwt jwt = new Jwt();

    private final Cookie cookie = new Cookie();

    private final Rotation rotation = new Rotation();

    private final ClientIp clientIp = new ClientIp();

    private final LoginLimiter loginLimiter = new LoginLimiter();

    public Jwt getJwt() {
        return jwt;
    }

    public Cookie getCookie() {
        return cookie;
    }

    public Rotation getRotation() {
        return rotation;
    }

    public ClientIp getClientIp() {
        return clientIp;
    }

    public LoginLimiter getLoginLimiter() {
        return loginLimiter;
    }

    /**
     * 登录失败限流存储（P2-4）：{@code memory}（默认，单实例内存）| {@code jdbc}（MySQL 共享，多实例一致）。
     *
     * <p>实际 Bean 选择由 {@code AuthConfiguration} 的 {@code @ConditionalOnProperty}
     * 读取同一属性完成；这里保留绑定便于配置校验与可读性。
     */
    public static class LoginLimiter {

        private String mode = "memory";

        public String getMode() {
            return mode;
        }

        public void setMode(String mode) {
            this.mode = mode;
        }
    }

    /**
     * 客户端 IP 解析配置（P1 加固）：登录限流的可信代理 CIDR。
     *
     * <p>默认仅回环（本机直连开发）；Docker 部署须在 compose 显式填入
     * Nginx 所在网段，否则经代理的请求会按容器 IP 聚合，限流粒度退化。
     */
    public static class ClientIp {

        /** 仅当 socket 对端命中这些 CIDR 时才采信 X-Real-IP；默认仅回环。 */
        private List<String> trustedProxies = List.of("127.0.0.1/32", "::1/128");

        public List<String> getTrustedProxies() {
            return trustedProxies;
        }

        public void setTrustedProxies(List<String> trustedProxies) {
            this.trustedProxies = trustedProxies;
        }
    }

    /**
     * E.22-A-R3e：refresh 幂等暂存的 AES 密钥配置。
     *
     * <p>环境变量（与 JWT keys 同一注入模式）：
     * <pre>
     * APP_AUTH_ROTATION_ACTIVE_KID=k1
     * APP_AUTH_ROTATION_KEYS=k1:&lt;base64 32B&gt;,k2:&lt;base64 32B&gt;
     * </pre>
     * 缺 {@code active-kid} = 幂等能力关闭（登录不签发 rotationKey）；一旦配置但内容非法，
     * 启动失败（fail-closed）。
     */
    public static class Rotation {

        /** 用于加密的 KID；缺失即关闭幂等暂存能力。 */
        private String activeKid;

        /** {@code kid:base64,kid2:base64}；密钥不得入库、入仓、入日志。 */
        private String keys;

        public String getActiveKid() {
            return activeKid;
        }

        public void setActiveKid(String activeKid) {
            this.activeKid = activeKid;
        }

        public String getKeys() {
            return keys;
        }

        public void setKeys(String keys) {
            this.keys = keys;
        }
    }

    /**
     * refresh cookie 属性配置（E.2-C2-c1 C3）。
     *
     * <p><b>fail-closed</b>：{@code secure} 默认 {@code true}——配置缺失 = 最安全值，
     * 生产环境不配置即得到 {@code Secure} cookie。开发环境（本地 http）
     * 必须<b>显式</b>设置 {@code app.auth.cookie.secure=false} 才能关闭，
     * 不存在"忘了配置反而更安全值被关掉"的路径。
     * 其余属性（HttpOnly / SameSite=Strict / Path / Max-Age）为契约固定值，
     * <b>不</b>可配置（见 {@code RefreshCookieWriter}）。
     */
    public static class Cookie {

        /** {@code Set-Cookie} 的 {@code Secure} 属性；默认 {@code true}（fail-closed）。 */
        private boolean secure = true;

        public boolean isSecure() {
            return secure;
        }

        public void setSecure(boolean secure) {
            this.secure = secure;
        }
    }

    /** JWT 相关配置。 */
    public static class Jwt {

        /** 主密钥标识；用于签发。缺失即视为认证未启用。 */
        private String primaryKid;

        /** 签发方标识，写入 {@code iss}。 */
        private String issuer = "jobpilot-api";

        /** 受众标识，写入 {@code aud}。 */
        private String audience = "jobpilot-web";

        /** kid → base64 密钥。可同时存在多把（轮换期新旧并存）。 */
        private Map<String, String> keys = new LinkedHashMap<>();

        public String getPrimaryKid() {
            return primaryKid;
        }

        public void setPrimaryKid(String primaryKid) {
            this.primaryKid = primaryKid;
        }

        public String getIssuer() {
            return issuer;
        }

        public void setIssuer(String issuer) {
            this.issuer = issuer;
        }

        public String getAudience() {
            return audience;
        }

        public void setAudience(String audience) {
            this.audience = audience;
        }

        public Map<String, String> getKeys() {
            return keys;
        }

        public void setKeys(Map<String, String> keys) {
            this.keys = keys == null ? new LinkedHashMap<>() : keys;
        }
    }
}
