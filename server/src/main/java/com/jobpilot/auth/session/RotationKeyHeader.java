package com.jobpilot.auth.session;

import java.util.regex.Pattern;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * {@code X-Rotation-Id} 请求头的四态判定（R3b §2.4 / addendum §2）。
 *
 * <ul>
 *   <li>absent → {@code null}，不记日志；</li>
 *   <li>malformed → {@code null}，WARN 只记 {@code rotation_key_malformed=true}（不记值）；</li>
 *   <li>格式合法 → 返回原值，交由服务端与 family 的 hash 比对；</li>
 *   <li>明文值与 hash 一律不写日志。</li>
 * </ul>
 */
public final class RotationKeyHeader {

    /** 契约头名。 */
    public static final String NAME = "X-Rotation-Id";

    /** 与 refresh token 同形态：32 字节 base64url 无填充 = 43 字符。 */
    private static final Pattern FORMAT = Pattern.compile("^[A-Za-z0-9_-]{43}$");

    private static final Logger log = LoggerFactory.getLogger(RotationKeyHeader.class);

    private RotationKeyHeader() {
    }

    /**
     * 清洗请求头：缺失/空白视为 absent；格式非法视为 malformed（等同 absent + WARN）。
     *
     * @return 合法值原样返回；否则 {@code null}
     */
    public static String sanitize(String raw) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        if (!FORMAT.matcher(raw).matches()) {
            log.warn("rotation_key_malformed=true");
            return null;
        }
        return raw;
    }
}
