package com.jobpilot.auth.token;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.Base64;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.regex.Pattern;

import javax.crypto.spec.SecretKeySpec;

/**
 * JWT 签名密钥注册表（E.2-C2-a）。
 *
 * <p><b>设计要点</b>：
 * <ul>
 *   <li><b>一个 {@code kid} 对应一把密钥</b>，配置里指定其中之一为 primary；primary <b>只用于签发</b>，
 *       其余密钥<b>只用于验签</b>。这样轮换期间新旧令牌都能通过，不需要"停机换密钥"。</li>
 *   <li><b>全长校验在构造期完成</b>：密钥短于 32 字节、base64 非法、primary 缺失，一律抛异常。
 *       因为本类由 Spring 在启动时创建，抛异常 = <b>应用起不来</b>，也就是 fail-closed。
 *       反过来（启动成功但密钥是空的/默认的）会让所有令牌都可被伪造，那才是灾难。</li>
 *   <li><b>不提供 {@code kid} 通配或默认回落</b>：未知 {@code kid} 一律返回 {@code null}，
 *       由调用方当作无效令牌处理。</li>
 * </ul>
 *
 * <p>密钥来源是环境变量（经 {@code AuthProperties}），不落库、不入仓、不写日志。
 */
public final class JwtKeyRegistry {

    /** HS256 的安全下限：256 bit。短于此值的密钥必须拒绝，不能"补齐"。 */
    public static final int MIN_SECRET_BYTES = 32;

    /** {@code kid} 允许的形态：便于放进 JSON 头与日志，不含分隔符。 */
    private static final Pattern KID_PATTERN = Pattern.compile("^[A-Za-z0-9_-]{1,32}$");

    private final String primaryKid;

    private final Map<String, SecretKeySpec> keys;

    /**
     * @param primaryKid 主密钥标识（用于签发）
     * @param keys       标识 → base64 编码的密钥字节
     * @throws IllegalArgumentException 任一校验不通过（调用方应让它冒泡成启动失败）
     */
    public JwtKeyRegistry(String primaryKid, Map<String, String> keys) {
        if (primaryKid == null || primaryKid.isBlank()) {
            throw new IllegalArgumentException("JWT primary-kid 未配置");
        }
        if (!KID_PATTERN.matcher(primaryKid).matches()) {
            throw new IllegalArgumentException("JWT primary-kid 形态非法（只允许 [A-Za-z0-9_-]{1,32}）");
        }
        if (keys == null || keys.isEmpty()) {
            throw new IllegalArgumentException("JWT 签名密钥未配置");
        }

        Map<String, SecretKeySpec> parsed = new LinkedHashMap<>();
        for (Map.Entry<String, String> entry : keys.entrySet()) {
            String kid = entry.getKey();
            if (kid == null || !KID_PATTERN.matcher(kid).matches()) {
                throw new IllegalArgumentException("JWT kid 形态非法：" + kid);
            }
            byte[] secret = decode(entry.getValue(), kid);
            if (secret.length < MIN_SECRET_BYTES) {
                throw new IllegalArgumentException(
                        "JWT 密钥 " + kid + " 长度不足 " + MIN_SECRET_BYTES + " 字节（HS256 的安全下限）");
            }
            parsed.put(kid, new SecretKeySpec(secret, "HmacSHA256"));
        }

        if (!parsed.containsKey(primaryKid)) {
            throw new IllegalArgumentException(
                    "JWT primary-kid=" + primaryKid + " 不在密钥表中（可用：" + parsed.keySet() + "）");
        }

        this.primaryKid = primaryKid;
        this.keys = Collections.unmodifiableMap(parsed);
    }

    private static byte[] decode(String base64, String kid) {
        if (base64 == null || base64.isBlank()) {
            throw new IllegalArgumentException("JWT 密钥 " + kid + " 为空");
        }
        try {
            return Base64.getDecoder().decode(base64.trim());
        } catch (IllegalArgumentException ex) {
            throw new IllegalArgumentException("JWT 密钥 " + kid + " 不是合法的 Base64");
        }
    }

    /** 当前用于签发的 {@code kid}。 */
    public String primaryKid() {
        return primaryKid;
    }

    /** 当前用于签发的密钥。 */
    public SecretKeySpec primaryKey() {
        return keys.get(primaryKid);
    }

    /**
     * 按 {@code kid} 取验签密钥。
     *
     * @return 未知 {@code kid} 返回 {@code null}（调用方必须视为无效令牌，不得回落）
     */
    public SecretKeySpec keyFor(String kid) {
        if (kid == null) {
            return null;
        }
        return keys.get(kid);
    }

    /** 已加载的 {@code kid} 集合（只读，供启动日志与测试断言；不含密钥内容）。 */
    public java.util.Set<String> knownKids() {
        return keys.keySet();
    }

    /**
     * 便于测试与排障的短标识：<b>不暴露密钥</b>，只给出 kid 与其指纹前 8 位。
     *
     * <p>指纹取 SHA-256(secret) 的十六进制前 8 位——它无法反推密钥，但能让"换了哪把密钥"
     * 在日志里可辨认。
     */
    public String fingerprint(String kid) {
        SecretKeySpec key = keyFor(kid);
        if (key == null) {
            return "-";
        }
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(key.getEncoded());
            StringBuilder sb = new StringBuilder();
            for (int i = 0; i < 4; i++) {
                sb.append(String.format("%02x", digest[i]));
            }
            return sb.toString();
        } catch (java.security.NoSuchAlgorithmException ex) {
            return "-";
        }
    }

    @Override
    public String toString() {
        // 绝不输出密钥内容
        return "JwtKeyRegistry{primary=" + primaryKid + ", kids=" + keys.keySet()
                + ", charset=" + StandardCharsets.US_ASCII.name() + "}";
    }
}
