package com.jobpilot.claim.domain;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.UUID;

/**
 * Claim 业务 ID 与文本哈希的生成规则（集中一处，便于审计"这串 ID 从哪来"）。
 *
 * <p>ID 形态与设计示例一致（{@code phase-d-database-design.md} L242）：
 * <pre>
 *   family : cf_&lt;16 hex&gt;
 *   claim  : c_&lt;family 后缀&gt;_v&lt;versionNo&gt;
 *   evidence: ev_&lt;16 hex&gt;
 * </pre>
 * 全部为 ASCII、长度远小于 64，符合列定义 {@code VARCHAR(64) ascii_bin}。
 *
 * <p>claim_id 由 family+版本确定性推导：同一 family 的 v2 必然叫
 * {@code c_xxxxxxxx_v2}，排障时肉眼即可看出归属与版本，不需要再查表。
 */
public final class ClaimIds {

    private ClaimIds() {
    }

    /** 新的事实族 ID。 */
    public static String newFamilyId() {
        return "cf_" + randomHex();
    }

    /** 由 family + 版本号推导版本级业务 ID。 */
    public static String claimId(String claimFamilyId, int versionNo) {
        if (claimFamilyId == null || !claimFamilyId.startsWith("cf_")) {
            throw new IllegalArgumentException("claimFamilyId 必须以 cf_ 开头：" + claimFamilyId);
        }
        if (versionNo < 1) {
            throw new IllegalArgumentException("versionNo 必须从 1 开始");
        }
        return "c_" + claimFamilyId.substring(3) + "_v" + versionNo;
    }

    /** 新的证据业务 ID。 */
    public static String newEvidenceId() {
        return "ev_" + randomHex();
    }

    /** 文本的 SHA-256（UTF-8 字节，小写十六进制）。 */
    public static String sha256Hex(String text) {
        if (text == null) {
            throw new IllegalArgumentException("text 不能为 null");
        }
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            return HexFormat.of().formatHex(digest.digest(text.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException ex) {
            throw new IllegalStateException("JVM 缺少 SHA-256", ex);
        }
    }

    private static String randomHex() {
        return UUID.randomUUID().toString().replace("-", "").substring(0, 16);
    }
}
