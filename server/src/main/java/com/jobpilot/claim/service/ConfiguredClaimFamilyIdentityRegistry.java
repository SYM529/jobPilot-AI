package com.jobpilot.claim.service;

import java.util.List;
import java.util.Locale;

import com.jobpilot.claim.domain.ClaimIdentityStatus;

/**
 * 由配置承载的身份状态注册表（{@code pending_identity} 的<B>临时</B>落地方式）。
 *
 * <p><b>为什么放在配置里</b>：family 身份状态的数据库承载尚未进入 DDL 规格
 * （architecture L327 逐字说明），本阶段被明确禁止新增列/表。与其编造一个
 * "identity_status" 列（那会把待裁决项悄悄变成既成事实），不如把它做成
 * <b>显式、可审计、可替换</b>的配置：运维把待核验的族列进来，整族即被排除。
 *
 * <p>配置格式（{@code app.claims.pending-identity-families}）：
 * <pre>
 *   app:
 *     claims:
 *       pending-identity-families:
 *         - "cf_a1b2"          # 所有用户的该族都视为身份待定
 *         - "42:cf_deadbeef"   # 仅 userId=42 的该族
 * </pre>
 * 未列出的族一律视为 {@link ClaimIdentityStatus#CONFIRMED}。
 *
 * <p><b>不做什么</b>：不读 claim 文本、不看置信度、不接受请求参数——
 * 身份判定不能被数据内容或调用方影响（claims-verifier L109）。
 */
public class ConfiguredClaimFamilyIdentityRegistry implements ClaimFamilyIdentityRegistry {

    private final List<String> pendingEntries;

    public ConfiguredClaimFamilyIdentityRegistry(List<String> pendingEntries) {
        this.pendingEntries = pendingEntries == null ? List.of() : List.copyOf(pendingEntries);
    }

    @Override
    public ClaimIdentityStatus statusOf(long userId, String claimFamilyId) {
        if (claimFamilyId == null || claimFamilyId.isBlank()) {
            // 没有 family 的事实不可能被正常消费：按待定处理（fail-closed）
            return ClaimIdentityStatus.PENDING_IDENTITY;
        }
        String family = claimFamilyId.trim();
        String scoped = userId + ":" + family;
        for (String raw : pendingEntries) {
            if (raw == null) {
                continue;
            }
            String entry = raw.trim();
            if (entry.isEmpty()) {
                continue;
            }
            if (entry.equals(family) || entry.equals(scoped)) {
                return ClaimIdentityStatus.PENDING_IDENTITY;
            }
            // 兼容大小写误写：family 是 ascii_bin（大小写敏感），
            // 但配置是人写的，这里只做"更严格"的匹配（不会把 CONFIRMED 误判成待定）
            if (entry.toLowerCase(Locale.ROOT).equals(family.toLowerCase(Locale.ROOT))) {
                return ClaimIdentityStatus.PENDING_IDENTITY;
            }
        }
        return ClaimIdentityStatus.CONFIRMED;
    }

    /**
     * 列出该用户当前待定的事实族（E.13 身份待定工作区）。
     *
     * <p>解析规则与 {@link #statusOf} 完全一致：
     * <ul>
     *   <li>{@code "cf_xxx"} —— 对所有用户生效，原样返回；</li>
     *   <li>{@code "42:cf_xxx"} —— 仅当 userId=42 时返回 {@code cf_xxx}；</li>
     *   <li>空条目、空族名、非法前缀一律跳过（配置是人写的，不能让一条脏数据
     *       把整个工作区打成 500）。</li>
     * </ul>
     *
     * <p><b>只列举，不判定、不合并</b>：返回的是族 id，不是 Claim；
     * 取哪些 Claim 由调用方按 (userId, family) 查，仍然走租户隔离。
     * 这里<b>不</b>做大小写归一——family 是 {@code ascii_bin}（区分大小写），
     * 把配置原文当族名交给仓储查询，查不到就是查不到，不猜。
     */
    @Override
    public List<String> pendingFamiliesForUser(long userId) {
        if (pendingEntries.isEmpty()) {
            return List.of();
        }
        String userIdText = Long.toString(userId);
        List<String> families = new java.util.ArrayList<>();
        for (String raw : pendingEntries) {
            if (raw == null) {
                continue;
            }
            String entry = raw.trim();
            if (entry.isEmpty()) {
                continue;
            }
            int colon = entry.indexOf(':');
            if (colon < 0) {
                addIfAbsent(families, entry);
                continue;
            }
            String prefix = entry.substring(0, colon).trim();
            String family = entry.substring(colon + 1).trim();
            if (prefix.equals(userIdText) && !family.isEmpty()) {
                addIfAbsent(families, family);
            }
        }
        return List.copyOf(families);
    }

    private static void addIfAbsent(List<String> target, String value) {
        if (!target.contains(value)) {
            target.add(value);
        }
    }
}
