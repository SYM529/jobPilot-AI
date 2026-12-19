package com.jobpilot.job.domain;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.Locale;

/**
 * 职位去重键与字段归一（E.3-B）。
 *
 * <p><b>算法状态声明</b>：{@code dedupe_key} 的构成规则在冻结设计中
 * "长度/算法未定"（ddl-spec §3.9 L401 → Q-12 待决），但列是 {@code NOT NULL}
 * 且参与 {@code UNIQUE(user_id, dedupe_key)}。本类给出<b>最小、可解释</b>的实现：
 *
 * <pre>dedupe_key = sha256_hex( company_normalized | '\u0001' | title_normalized | '\u0001' | location_normalized | '\u0001' | jd_text_hash )</pre>
 *
 * <p>归一：{@link Locale#ROOT} 小写、连续空白折叠为单空格、去首尾。
 * 空的可空字段（如 location）以空串参与；JD 摘要为空时以空串参与。含义：同一用户的
 * "同公司 + 同职位名 + 同地点 + 同 JD 摘要"视为同一条岗位（去重）。同一岗位的
 * <b>不同 JD 版本</b>（如不同招聘批次 / 描述更新）视为不同条目，允许各自保存。
 * 这一选择不引入额外业务字段，也不改变 DDL；
 * 已登记为 Q-12 候选算法，裁决后可替换实现而不影响表结构。
 */
public final class JobDeduplication {

    private static final char SEPARATOR = '\u0001';

    private JobDeduplication() {
    }

    /** 归一化公司名（用于 company_normalized 与去重键）。 */
    public static String normalizeCompany(String company) {
        return normalize(company);
    }

    /** 归一化任意文本（小写 + 空白折叠 + trim）；null → 空串。 */
    public static String normalize(String value) {
        if (value == null) {
            return "";
        }
        return value.trim().replaceAll("\\s+", " ").toLowerCase(Locale.ROOT);
    }

    /**
     * 计算去重键。
     *
     * @param company  公司名（必填）
     * @param title    职位名（必填）
     * @param location 地点（可空）
     * @param jdText   原始职位描述（必填；以其 SHA-256 摘要参与去重）
     * @return 64 位小写十六进制 SHA-256
     */
    public static String dedupeKey(String company, String title, String location, String jdText) {
        String material = normalizeCompany(company) + SEPARATOR
                + normalize(title) + SEPARATOR
                + normalize(location) + SEPARATOR
                + (jdText == null ? "" : jdTextHash(jdText));
        return sha256Hex(material.getBytes(StandardCharsets.UTF_8));
    }

    /** JD 文本的摘要（可空输入返回 null）。 */
    public static String jdTextHash(String jdText) {
        if (jdText == null || jdText.isBlank()) {
            return null;
        }
        return sha256Hex(jdText.getBytes(StandardCharsets.UTF_8));
    }

    private static String sha256Hex(byte[] bytes) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            return HexFormat.of().formatHex(digest.digest(bytes));
        } catch (NoSuchAlgorithmException ex) {
            throw new IllegalStateException("JVM 缺少 SHA-256", ex);
        }
    }
}
