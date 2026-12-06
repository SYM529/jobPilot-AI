package com.jobpilot.match.parse;

import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.time.Clock;
import java.time.Instant;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;

/**
 * 内部调用签名器（E.4-A，与 FastAPI 侧 {@code app.core.internal_auth} 对应）。
 *
 * <p>签名原文（字段以 {@code \n} 分隔，末尾无换行）：
 * <pre>
 * METHOD
 * PATH
 * TIMESTAMP
 * NONCE
 * SHA256_HEX(body)
 * USER_ID
 * </pre>
 * 使用 HMAC-SHA256，输出小写十六进制。四项头部：
 * {@code X-JobPilot-Timestamp/Nonce/UserId/Signature}。
 *
 * <p><b>为什么 userId 在签名范围内</b>：AI 服务据此把 userId 当作可信身份，
 * 若不在签名内，任何能构造请求的一方便可替换成别人的 userId。
 *
 * <p><b>为什么不复用简历解析的调用方式</b>：{@code /documents/extract} 是 E.3-A
 * 的既有内部接口、当时没有身份语义（不传 userId）；匹配接口需要可信身份，
 * 因此必须签名。两者差异已登记在未实现边界报告中，建议后续统一。
 */
public class InternalCallSigner {

    /** 头部名（小写，HTTP 头大小写不敏感）。 */
    public static final String HEADER_TIMESTAMP = "X-JobPilot-Timestamp";

    public static final String HEADER_NONCE = "X-JobPilot-Nonce";

    public static final String HEADER_USER_ID = "X-JobPilot-UserId";

    public static final String HEADER_SIGNATURE = "X-JobPilot-Signature";

    private final String secret;

    private final Clock clock;

    public InternalCallSigner(String secret, Clock clock) {
        if (secret == null || secret.isBlank()) {
            throw new IllegalArgumentException("内部调用密钥不能为空");
        }
        this.secret = secret;
        this.clock = clock;
    }

    /**
     * 生成签名头部。
     *
     * @param method 大写 HTTP 方法
     * @param path   不含查询串的路径（须与 AI 侧 {@code request.url.path} 完全一致）
     * @param body   请求体原始字节
     * @param userId 可信用户标识（来自认证上下文）
     */
    public Map<String, String> sign(String method, String path, byte[] body, long userId) {
        String timestamp = Long.toString(Instant.now(clock).getEpochSecond());
        String nonce = UUID.randomUUID().toString().replace("-", "");
        String userIdText = Long.toString(userId);
        String signature = sign(secret, method, path, timestamp, nonce, body, userIdText);

        Map<String, String> headers = new LinkedHashMap<>();
        headers.put(HEADER_TIMESTAMP, timestamp);
        headers.put(HEADER_NONCE, nonce);
        headers.put(HEADER_USER_ID, userIdText);
        headers.put(HEADER_SIGNATURE, signature);
        return headers;
    }

    /** 计算签名（公开静态方法便于测试对照实现）。 */
    public static String sign(
            String secret,
            String method,
            String path,
            String timestamp,
            String nonce,
            byte[] body,
            String userId) {
        String bodyDigest = sha256Hex(body == null ? new byte[0] : body);
        String canonical = String.join("\n",
                method.toUpperCase(java.util.Locale.ROOT), path, timestamp, nonce, bodyDigest, userId);
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(secret.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
            return HexFormat.of().formatHex(mac.doFinal(canonical.getBytes(StandardCharsets.UTF_8)));
        } catch (GeneralSecurityException ex) {
            // 算法在本 JVM 上不可用属于环境故障，必须显式失败，不能降级为"无签名"
            throw new IllegalStateException("HmacSHA256 不可用", ex);
        }
    }

    private static String sha256Hex(byte[] body) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            return HexFormat.of().formatHex(digest.digest(body));
        } catch (GeneralSecurityException ex) {
            throw new IllegalStateException("SHA-256 不可用", ex);
        }
    }
}
