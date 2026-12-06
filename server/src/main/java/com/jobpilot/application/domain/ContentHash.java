package com.jobpilot.application.domain;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;

/**
 * 内容哈希工具（{@code content_hash} 唯一真相源，G-T9：SHA-256 = 64 位小写十六进制）。
 *
 * <p>提取为独立工具，避免 JDBC 适配器反向依赖内存 Store。内存 Store 的
 * {@code sha256Hex} 委托到此，保证两条实现算出的哈希<b>逐字节一致</b>
 * ——否则审批的 content_hash 比对会在切换实现后集体失配。
 */
public final class ContentHash {

    private ContentHash() {
    }

    /** UTF-8 字节的 SHA-256，小写十六进制。 */
    public static String sha256Hex(String content) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            return HexFormat.of().formatHex(
                    digest.digest(content.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException ex) {
            throw new IllegalStateException("JVM 缺少 SHA-256", ex);
        }
    }
}
