package com.jobpilot.auth.token;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Date;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import javax.crypto.spec.SecretKeySpec;

import com.nimbusds.jose.JOSEObjectType;
import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.JWSHeader;
import com.nimbusds.jose.JWSObject;
import com.nimbusds.jose.Payload;
import com.nimbusds.jose.crypto.MACSigner;
import com.nimbusds.jose.crypto.MACVerifier;
import com.nimbusds.jwt.JWTClaimsSet;

/**
 * Access token 编解码（E.2-C2-a，D-2 决策：使用 Nimbus，不自写 JWT）。
 *
 * <p><b>规格来源</b>：{@code E.2-C1-ADR-004-revised-draft.md} §2.2。
 *
 * <p><b>三条不可协商的约束</b>：
 * <ol>
 *   <li><b>算法写死 HS256</b>：校验时先比对头部 {@code alg}，不等即拒。绝不调用任何
 *       "按令牌自身声明选择算法"的 API（那正是 {@code alg:none} 与算法混淆的成因）。</li>
 *   <li><b>{@code kid} 必须命中服务端密钥表</b>：不回落默认密钥、不接受令牌自带密钥。</li>
 *   <li><b>claim 白名单严格</b>：多一个字段也拒绝。这既是规范，也是"禁止 PII 进令牌"的执行手段——
 *       若有人往令牌里塞 {@code email}，这里会直接失败而不是默默放行。</li>
 * </ol>
 *
 * <p><b>TTL = 2 小时</b>，来自 ADR-002 §3（"沿用冻结设计 §6.1"），<b>不得自行调整</b>。
 */
public final class JwtCodec {

    /** 冻结值（ADR-002 §3）。修改需先改 ADR，不得在代码里"顺手"调整。 */
    public static final Duration ACCESS_TOKEN_TTL = Duration.ofHours(2);

    /** 允许的时钟偏移。不得放大——放大等于延长令牌寿命。 */
    public static final Duration CLOCK_SKEW = Duration.ofSeconds(60);

    /** 载荷允许的字段（精确集合，多一少一都拒绝）。 */
    private static final Set<String> ALLOWED_CLAIMS =
            Set.of("iss", "aud", "sub", "iat", "exp", "jti");

    private final JwtKeyRegistry keyRegistry;

    private final String issuer;

    private final String audience;

    private final Clock clock;

    public JwtCodec(JwtKeyRegistry keyRegistry, String issuer, String audience, Clock clock) {
        this.keyRegistry = keyRegistry;
        this.issuer = issuer;
        this.audience = audience;
        this.clock = clock;
    }

    /** access token 有效期（秒），供端点返回 {@code expiresIn}。 */
    public long accessTokenTtlSeconds() {
        return ACCESS_TOKEN_TTL.toSeconds();
    }

    /**
     * 签发 access token。
     *
     * @param userId 用户主键（必须为正）
     * @return 紧凑序列化的 JWS 字符串
     */
    public String issue(long userId) {
        if (userId <= 0) {
            throw new IllegalArgumentException("userId 必须为正整数");
        }
        Instant now = clock.instant();
        JWSHeader header = new JWSHeader.Builder(JWSAlgorithm.HS256)
                .type(JOSEObjectType.JWT)
                .keyID(keyRegistry.primaryKid())
                .build();

        JWTClaimsSet claims = new JWTClaimsSet.Builder()
                .issuer(issuer)
                .audience(audience)
                // JWT 规范要求 sub 为字符串；这里显式转成十进制，避免 Number 精度问题
                .subject(Long.toString(userId))
                .issueTime(Date.from(now))
                .expirationTime(Date.from(now.plus(ACCESS_TOKEN_TTL)))
                .jwtID(UUID.randomUUID().toString())
                .build();

        try {
            JWSObject jws = new JWSObject(header, new Payload(claims.toJSONObject()));
            jws.sign(new MACSigner(secretBytes()));
            return jws.serialize();
        } catch (Exception ex) {
            // 签发失败只可能是密钥问题（已在启动期校验过），属于服务端缺陷
            throw new IllegalStateException("access token 签发失败", ex);
        }
    }

    /**
     * 校验并解析 access token。
     *
     * <p>校验顺序固定（ADR-004 §2.2 的九步），任一步失败即抛 {@link InvalidTokenException}，
     * 不继续往下走。
     *
     * @param token 不含 {@code Bearer } 前缀的紧凑令牌
     * @return userId
     * @throws InvalidTokenException 任何校验失败
     */
    public long verify(String token) {
        if (token == null || token.isBlank()) {
            throw new InvalidTokenException("令牌为空");
        }

        JWSObject jws;
        try {
            jws = JWSObject.parse(token);
        } catch (Exception ex) {
            // 段数不对、base64url 非法、结构损坏都会走到这里
            throw new InvalidTokenException("令牌结构非法");
        }

        // ③ 头部：算法 / 类型 / kid
        JWSHeader header = jws.getHeader();
        if (!JWSAlgorithm.HS256.equals(header.getAlgorithm())) {
            // 这一条同时挡住 alg:none 与算法混淆（HS512/RS256 等）
            throw new InvalidTokenException("签名算法不被接受");
        }
        if (!JOSEObjectType.JWT.equals(header.getType())) {
            throw new InvalidTokenException("令牌类型不是 JWT");
        }
        String kid = header.getKeyID();
        SecretKeySpec key = keyRegistry.keyFor(kid);
        if (key == null) {
            throw new InvalidTokenException("kid 未在密钥表中");
        }

        // ④ 签名（恒定时间比较由 Nimbus 的 MACVerifier 负责）
        try {
            if (!jws.verify(new MACVerifier(key))) {
                throw new InvalidTokenException("签名不匹配");
            }
        } catch (InvalidTokenException ex) {
            throw ex;
        } catch (Exception ex) {
            throw new InvalidTokenException("签名校验失败");
        }

        // ⑤ 载荷：白名单 + 类型
        Map<String, Object> claims;
        try {
            claims = jws.getPayload().toJSONObject();
        } catch (Exception ex) {
            throw new InvalidTokenException("载荷不是合法 JSON");
        }
        if (claims == null) {
            throw new InvalidTokenException("载荷为空");
        }
        if (!ALLOWED_CLAIMS.equals(claims.keySet())) {
            // 缺字段或多字段都拒绝：多字段意味着有人往令牌里塞了不该有的东西
            throw new InvalidTokenException("载荷字段集合不符合白名单");
        }

        String iss = asString(claims.get("iss"), "iss");
        String aud = asString(claims.get("aud"), "aud");
        String sub = asString(claims.get("sub"), "sub");
        String jti = asString(claims.get("jti"), "jti");
        long iat = asEpochSecond(claims.get("iat"), "iat");
        long exp = asEpochSecond(claims.get("exp"), "exp");

        // ⑥ 签发方 / 受众
        if (!issuer.equals(iss)) {
            throw new InvalidTokenException("iss 不匹配");
        }
        if (!audience.equals(aud)) {
            throw new InvalidTokenException("aud 不匹配");
        }

        // ⑦ 签发时间：不得来自"未来"（含容忍）
        Instant now = clock.instant();
        Instant issuedAt = Instant.ofEpochSecond(iat);
        if (issuedAt.isAfter(now.plus(CLOCK_SKEW))) {
            throw new InvalidTokenException("iat 在未来");
        }

        // ⑧ 过期（含容忍）
        Instant expiresAt = Instant.ofEpochSecond(exp);
        if (now.isAfter(expiresAt.plus(CLOCK_SKEW))) {
            throw new InvalidTokenException("令牌已过期");
        }

        // jti 只做形态校验，不参与判定（无状态令牌不按 jti 撤销）
        if (jti.isBlank()) {
            throw new InvalidTokenException("jti 为空");
        }

        // ⑨ 主体：必须是正整数
        try {
            long userId = Long.parseLong(sub);
            if (userId <= 0) {
                throw new InvalidTokenException("sub 非正整数");
            }
            return userId;
        } catch (NumberFormatException ex) {
            throw new InvalidTokenException("sub 不是数字");
        }
    }

    private byte[] secretBytes() {
        byte[] encoded = keyRegistry.primaryKey().getEncoded();
        if (encoded == null) {
            throw new IllegalStateException("主密钥不可导出");
        }
        return encoded;
    }

    private static String asString(Object value, String name) {
        if (!(value instanceof String text) || text.isBlank()) {
            throw new InvalidTokenException(name + " 缺失或类型错误");
        }
        return text;
    }

    private static long asEpochSecond(Object value, String name) {
        if (!(value instanceof Number number)) {
            throw new InvalidTokenException(name + " 缺失或类型错误");
        }
        return number.longValue();
    }
}
