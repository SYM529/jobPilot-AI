package com.jobpilot.auth;

import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Arrays;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;

import com.nimbusds.jose.JOSEException;
import com.nimbusds.jose.JOSEObjectType;
import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.JWSHeader;
import com.nimbusds.jose.JWSObject;
import com.nimbusds.jose.Payload;
import com.nimbusds.jose.crypto.MACSigner;

import com.jobpilot.auth.token.JwtCodec;
import com.jobpilot.auth.token.JwtKeyRegistry;

/**
 * 认证测试夹具（E.2-C2-a）。
 *
 * <p><b>边界说明</b>：这里的 {@link #sign} / {@link #unsecuredToken} 只用于<b>构造测试输入</b>
 * （尤其是畸形、越权、算法混淆的恶意令牌）。生产代码的 {@code JwtCodec} 严格使用 Nimbus 解析，
 * 没有一行自行实现 JWT JSON / Base64URL / 签名解析——两者不是同一件事。
 *
 * <p><b>密钥说明</b>：以下字节全部是<b>固定填充的测试常量</b>，仅出现在测试源码中，
 * 不会写入任何配置文件、环境变量或生产 Bean；项目也<b>没有</b>提供"默认密钥"兜底。
 */
public final class AuthTestFixtures {

    public static final String ISSUER = "jobpilot-api";

    public static final String AUDIENCE = "jobpilot-web";

    public static final String PRIMARY_KID = "k1";

    public static final String OLD_KID = "k2";

    /** 固定时刻，让"过期 / 未来签发 / 容忍窗口"的断言可复现。 */
    public static final Instant NOW = Instant.parse("2026-01-01T00:00:00Z");

    private AuthTestFixtures() {
    }

    /** 生成确定内容的测试密钥字节。 */
    public static byte[] secret(int length, int fill) {
        byte[] bytes = new byte[length];
        Arrays.fill(bytes, (byte) fill);
        return bytes;
    }

    public static byte[] primarySecret() {
        return secret(32, 0x11);
    }

    public static byte[] oldSecret() {
        return secret(32, 0x22);
    }

    /** HS512 需要 512-bit 密钥，单独给一份，仅用于构造"算法混淆"输入。 */
    public static byte[] hs512Secret() {
        return secret(64, 0x33);
    }

    public static String b64(byte[] bytes) {
        return Base64.getEncoder().encodeToString(bytes);
    }

    public static String b64url(String raw) {
        return Base64.getUrlEncoder().withoutPadding()
                .encodeToString(raw.getBytes(StandardCharsets.UTF_8));
    }

    /** 含两把密钥的注册表：k1 为 primary（签发+验签），k2 仅验签（模拟轮换期）。 */
    public static JwtKeyRegistry registry() {
        Map<String, String> keys = new LinkedHashMap<>();
        keys.put(PRIMARY_KID, b64(primarySecret()));
        keys.put(OLD_KID, b64(oldSecret()));
        return new JwtKeyRegistry(PRIMARY_KID, keys);
    }

    public static JwtCodec codec() {
        return codec(Clock.fixed(NOW, ZoneOffset.UTC));
    }

    public static JwtCodec codec(Clock clock) {
        return new JwtCodec(registry(), ISSUER, AUDIENCE, clock);
    }

    /** 构造一份字段齐全、时间合法的载荷（白名单恰好 6 项）。 */
    public static Map<String, Object> claims(long userId, Instant iat, Instant exp) {
        Map<String, Object> claims = new LinkedHashMap<>();
        claims.put("iss", ISSUER);
        claims.put("aud", AUDIENCE);
        claims.put("sub", Long.toString(userId));
        claims.put("iat", iat.getEpochSecond());
        claims.put("exp", exp.getEpochSecond());
        claims.put("jti", UUID.randomUUID().toString());
        return claims;
    }

    public static Map<String, Object> validClaims(long userId) {
        return claims(userId, NOW.minusSeconds(60), NOW.plusSeconds(7200));
    }

    /**
     * 用指定算法、kid、密钥签一个令牌（测试输入构造器）。
     * 允许故意传入与 header 不匹配的密钥，用来验证"按 kid 取密钥、不尝试全部密钥"。
     */
    public static String sign(
            JWSAlgorithm algorithm, String kid, Map<String, Object> claims, byte[] secret) {
        JWSHeader.Builder headerBuilder = new JWSHeader.Builder(algorithm)
                .type(JOSEObjectType.JWT);
        if (kid != null) {
            headerBuilder.keyID(kid);
        }
        JWSHeader header = headerBuilder.build();
        JWSObject jws = new JWSObject(header, new Payload(claims));
        try {
            jws.sign(new MACSigner(secret));
            return jws.serialize();
        } catch (JOSEException ex) {
            throw new IllegalStateException("测试令牌构造失败", ex);
        }
    }

    /** 未签名（{@code alg:none} 类）令牌：手工拼接紧凑串，签名段为空。 */
    public static String unsecuredToken(String alg, Map<String, Object> claims) {
        String headerJson = "{\"alg\":\"" + alg
                + "\",\"typ\":\"JWT\",\"kid\":\"" + PRIMARY_KID + "\"}";
        return b64url(headerJson) + "." + b64url(toJson(claims)) + ".";
    }

    /**
     * 测试载荷的极简 JSON 序列化：只处理本夹具用到的 String / Number / null，
     * 刻意不引第三方库，避免"测试代码依赖某个库的便利方法是否存在"。
     * 这不是生产 JWT 实现——生产端完全由 Nimbus 处理。
     */
    private static String toJson(Map<String, Object> claims) {
        StringBuilder json = new StringBuilder("{");
        boolean first = true;
        for (Map.Entry<String, Object> entry : claims.entrySet()) {
            if (!first) {
                json.append(',');
            }
            first = false;
            json.append('"').append(entry.getKey()).append("\":");
            Object value = entry.getValue();
            if (value instanceof Number) {
                json.append(value);
            } else if (value == null) {
                json.append("null");
            } else {
                json.append('"')
                        .append(String.valueOf(value).replace("\\", "\\\\").replace("\"", "\\\""))
                        .append('"');
            }
        }
        return json.append('}').toString();
    }
}
