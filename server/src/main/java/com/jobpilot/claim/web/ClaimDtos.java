package com.jobpilot.claim.web;

import java.math.BigDecimal;
import java.util.List;

import com.jobpilot.claim.domain.Claim;
import com.jobpilot.claim.domain.ClaimEvidence;
import com.jobpilot.claim.domain.ClaimIdentityStatus;
import com.jobpilot.claim.domain.ClaimLocator;
import com.jobpilot.claim.service.ClaimService;

/**
 * 事实层对外视图（E.4-D）。
 *
 * <p><b>不下发</b>：主键 {@code id}、{@code userId}、任何哈希值。
 * 业务 ID（{@code claimId / claimFamilyId / evidenceId}）足够前端定位，
 * 主键属于数据库内部标识，给出去只增加枚举面。
 *
 * <p><b>证据只给片段</b>：{@code evidenceText} 是<b>被引用的那一小段原文</b>，
 * 不是整份简历；定位信息完整给出，用户可回到简历核对。
 */
public final class ClaimDtos {

    private ClaimDtos() {
    }

    /** 定位四要素（与 {@code locator} JSON 键一致；{@code paragraph} 1-based，可为 null；E.9-R1 / R2）。 */
    public record Locator(Integer page, Integer paragraph, int charStart, int charEnd) {

        static Locator from(ClaimLocator locator) {
            return locator == null
                    ? null
                    : new Locator(locator.page(), locator.paragraph(),
                            locator.charStart(), locator.charEnd());
        }
    }

    /** 证据。 */
    public record Evidence(
            String evidenceId,
            String evidenceType,
            String evidenceText,
            Locator locator,
            /** 简历摘录证据锚定的版本（E.5-E：来源追溯；用户陈述为 null）。 */
            Long resumeVersionId,
            String statementSource,
            String statedAt,
            String createdAt,
            /** 指向替代它的新证据；null = 当前有效。 */
            String supersededByEvidenceId) {

        static Evidence from(ClaimEvidence row) {
            return new Evidence(
                    row.evidenceId(),
                    row.evidenceType().dbValue(),
                    row.evidenceText(),
                    Locator.from(row.locator()),
                    row.resumeVersionId(),
                    row.statementSource() == null ? null : row.statementSource().dbValue(),
                    row.statedAt() == null ? null : row.statedAt().toString(),
                    row.createdAt().toString(),
                    row.supersededByEvidenceId());
        }
    }

    /** 事实版本。 */
    public record ClaimVersion(
            String claimId,
            String claimFamilyId,
            int versionNo,
            String claimType,
            String claimText,
            String sourceType,
            String verificationStatus,
            /** AI 提取置信度；用户提供时为 null（不是"0 置信度"）。 */
            BigDecimal confidence,
            /** 是否为该 family 的最新版本（只有最新版本参与匹配）。 */
            boolean latest,
            String createdAt,
            String updatedAt) {

        static ClaimVersion from(Claim claim, boolean latest) {
            return new ClaimVersion(
                    claim.claimId(),
                    claim.claimFamilyId(),
                    claim.versionNo(),
                    claim.claimType().dbValue(),
                    claim.claimText(),
                    claim.sourceType().dbValue(),
                    claim.verificationStatus().dbValue(),
                    claim.confidence(),
                    latest,
                    claim.createdAt().toString(),
                    claim.updatedAt().toString());
        }
    }

    /** 详情：当前版本 + 全部版本 + 全部证据（含已被替代的） + 身份状态。 */
    public record Detail(
            ClaimVersion claim,
            List<ClaimVersion> versions,
            List<Evidence> evidence,
            String identityStatus,
            boolean pendingIdentity) {

        static Detail from(ClaimService.ClaimDetail detail) {
            int latestVersion = detail.versions().stream()
                    .mapToInt(Claim::versionNo)
                    .max()
                    .orElse(detail.claim().versionNo());
            return new Detail(
                    ClaimVersion.from(detail.claim(), detail.claim().versionNo() == latestVersion),
                    detail.versions().stream()
                            .map(item -> ClaimVersion.from(item, item.versionNo() == latestVersion))
                            .toList(),
                    detail.evidence().stream().map(Evidence::from).toList(),
                    detail.identity().apiValue(),
                    detail.identity().apiValue().equals("pending_identity"));
        }
    }

    /**
     * 列表项（不含证据体，避免列表把整库证据拖出来）。
     *
     * <p>E.13 新增 {@code identityStatus / pendingIdentity}：列表必须能区分
     * "身份待定"与"待确认/已确认"，否则界面会把待定事实显示成普通事实——
     * 那正是 E.5 正式裁决禁止的展示。它们来自 {@code ClaimFamilyIdentityRegistry}
     * （配置端口），不是数据库列。
     */
    public record Item(
            String claimId,
            String claimFamilyId,
            int versionNo,
            String claimType,
            String claimText,
            String sourceType,
            String verificationStatus,
            String identityStatus,
            boolean pendingIdentity,
            String createdAt) {

        static Item from(Claim claim, ClaimIdentityStatus identity) {
            return new Item(
                    claim.claimId(),
                    claim.claimFamilyId(),
                    claim.versionNo(),
                    claim.claimType().dbValue(),
                    claim.claimText(),
                    claim.sourceType().dbValue(),
                    claim.verificationStatus().dbValue(),
                    identity.apiValue(),
                    identity == ClaimIdentityStatus.PENDING_IDENTITY,
                    claim.createdAt().toString());
        }
    }

    /** 分页包络（api-convention §6）。 */
    public record Page(List<Item> items, int page, int pageSize, long total, int totalPages) {
    }
}
