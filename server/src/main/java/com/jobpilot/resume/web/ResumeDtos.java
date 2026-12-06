package com.jobpilot.resume.web;

import java.math.BigDecimal;
import java.util.List;

import com.jobpilot.claim.domain.ClaimEvidence;
import com.jobpilot.claim.domain.ClaimLocator;
import com.jobpilot.claim.service.ClaimService;
import com.jobpilot.resume.domain.Resume;
import com.jobpilot.resume.domain.ResumeVersion;
import com.jobpilot.resume.service.ResumeOverviewService;

/**
 * 简历相关响应 DTO（E.3-A，E.12 扩展）。
 *
 * <p>刻意不含 {@code userId} / {@code original_file_key} / {@code file_sha256} /
 * {@code content_hash} 等内部字段——它们要么是隔离键，要么是服务端完整性指纹，
 * 泄露出去只会扩大攻击面。
 *
 * <p><b>E.12 新增字段的原则</b>：
 * <ul>
 *   <li>全部<b>加性</b>（旧消费方按名字取值，新增字段不影响）；</li>
 *   <li>全部来自真实查询：{@code versionCount / latestVersionNo / lastVersionAt}
 *       来自 {@code resume_versions} 聚合，{@code evidenceCount / claimCount}
 *       来自 {@code claim_evidence} 聚合；</li>
 *   <li><b>没有</b> {@code updatedAt}：{@code resumes} 表（V3）没有该列，
 *       不为了页面好看伪造一个"更新时间"。页面展示的是
 *       {@code lastVersionAt}（最近一次版本创建时间），口径由字段名自己说明。</li>
 * </ul>
 */
public final class ResumeDtos {

    private ResumeDtos() {
    }

    /** 列表项。 */
    public record Summary(
            long id,
            String title,
            String fileType,
            String parseStatus,
            Long currentVersionId,
            String createdAt,
            /** 版本总数（真实聚合；无版本为 0）。 */
            int versionCount,
            /** 最大版本号（无版本时为 {@code null}，<b>不是 0</b>）。 */
            Integer latestVersionNo,
            /** 最近一次版本创建时间（无版本时为 {@code null}）。 */
            String lastVersionAt) {

        public static Summary from(ResumeOverviewService.ResumeOverview overview) {
            Resume resume = overview.resume();
            return new Summary(
                    resume.id(),
                    resume.title(),
                    resume.fileType().extension(),
                    resume.parseStatus().dbValue(),
                    resume.currentVersionId(),
                    resume.createdAt().toString(),
                    overview.versionCount(),
                    overview.latestVersionNo(),
                    overview.lastVersionAt() == null ? null : overview.lastVersionAt().toString());
        }
    }

    /** 详情：含当前版本内容（解析失败时为 null）。 */
    public record Detail(
            long id,
            String title,
            String fileType,
            String parseStatus,
            Long currentVersionId,
            String createdAt,
            int versionCount,
            Integer latestVersionNo,
            String lastVersionAt,
            VersionDetail currentVersion) {

        public static Detail from(ResumeOverviewService.ResumeOverview overview,
                ResumeVersion currentVersion) {
            Resume resume = overview.resume();
            return new Detail(
                    resume.id(),
                    resume.title(),
                    resume.fileType().extension(),
                    resume.parseStatus().dbValue(),
                    resume.currentVersionId(),
                    resume.createdAt().toString(),
                    overview.versionCount(),
                    overview.latestVersionNo(),
                    overview.lastVersionAt() == null ? null : overview.lastVersionAt().toString(),
                    currentVersion == null ? null : VersionDetail.from(currentVersion));
        }
    }

    /**
     * 版本列表项。
     *
     * @param fileType      文件类型（同一简历的全部版本相同，取自简历行）
     * @param current       是否当前版本（取自 {@code resumes.current_version_id}，
     *                      <b>不由前端按版本号推断</b>）
     * @param evidenceCount 该版本当前有效证据条数
     * @param claimCount    这些证据指向的不同事实数
     */
    public record VersionSummary(
            long id,
            int versionNo,
            String source,
            String fileType,
            boolean current,
            int evidenceCount,
            int claimCount,
            String createdAt) {

        public static VersionSummary from(
                ResumeOverviewService.VersionOverview overview, String fileType) {
            ResumeVersion version = overview.version();
            return new VersionSummary(
                    version.id(),
                    version.versionNo(),
                    version.source().dbValue(),
                    fileType,
                    overview.current(),
                    overview.evidenceCount(),
                    overview.claimCount(),
                    version.createdAt().toString());
        }

        public static List<VersionSummary> from(
                List<ResumeOverviewService.VersionOverview> overviews, String fileType) {
            return overviews.stream().map(item -> from(item, fileType)).toList();
        }
    }

    /** 版本详情（含文本）。 */
    public record VersionDetail(
            long id,
            int versionNo,
            String source,
            String createdAt,
            String content) {

        public static VersionDetail from(ResumeVersion version) {
            return new VersionDetail(
                    version.id(), version.versionNo(), version.source().dbValue(),
                    version.createdAt().toString(), version.content());
        }
    }

    // ------------------------------------------------------------------
    // E12-5：版本证据关联
    // ------------------------------------------------------------------

    /**
     * 定位四要素（与 {@code claim_evidence.locator} 的 JSON 键一致）。
     *
     * <p>{@code paragraph} <b>1-based</b>，允许 {@code null}（E.9-R2：无法可靠归属段落，
     * 但键必须存在——DTO 里始终有该字段，null 就是"已知无法确定"）；
     * {@code page} 允许 {@code null}（Q-25 待决：无页码文种）。
     * 二者显式 null 与"缺键"含义不同，这里不存在"缺键"的表示方式。
     */
    public record Locator(Integer page, Integer paragraph, int charStart, int charEnd) {

        static Locator from(ClaimLocator locator) {
            return locator == null
                    ? null
                    : new Locator(locator.page(), locator.paragraph(),
                            locator.charStart(), locator.charEnd());
        }
    }

    /**
     * 证据（只给被引用的片段，不给整份简历）。
     *
     * @param resumeVersionId 该证据锚定的简历版本（{@code resume_excerpt} 必有；
     *                        用户陈述证据为 null）
     * @param locatorComplete 定位是否"全部知道"：{@code page} 与 {@code paragraph}
     *                        都有值才算完整。<b>不完整不等于缺陷</b>——
     *                        page 可空（Q-25）、paragraph 可空（E.9-R2）都是合法状态，
     *                        页面据此显示"段落未标注"而不是"证据无效"。
     */
    public record EvidenceView(
            String evidenceId,
            String evidenceType,
            String evidenceText,
            Locator locator,
            Long resumeVersionId,
            String statementSource,
            String statedAt,
            String createdAt,
            boolean locatorComplete) {

        static EvidenceView from(ClaimEvidence row) {
            ClaimLocator locator = row.locator();
            return new EvidenceView(
                    row.evidenceId(),
                    row.evidenceType().dbValue(),
                    row.evidenceText(),
                    Locator.from(locator),
                    row.resumeVersionId(),
                    row.statementSource() == null ? null : row.statementSource().dbValue(),
                    row.statedAt() == null ? null : row.statedAt().toString(),
                    row.createdAt().toString(),
                    locator != null && locator.page() != null && locator.paragraph() != null);
        }
    }

    /**
     * 某版本支撑的一条事实 + 它在该版本上的证据。
     *
     * @param pendingIdentity {@code true} 表示该事实所在家族身份待定——
     *                        这类事实<b>不参与</b>验证/匹配/生成，
     *                        页面必须与"已验证事实"分开显示
     */
    public record VersionClaimView(
            String claimId,
            String claimFamilyId,
            int versionNo,
            String claimType,
            String claimText,
            String sourceType,
            String verificationStatus,
            BigDecimal confidence,
            String identityStatus,
            boolean pendingIdentity,
            List<EvidenceView> evidence) {

        static VersionClaimView from(ClaimService.AnchoredClaim anchored) {
            return new VersionClaimView(
                    anchored.claim().claimId(),
                    anchored.claim().claimFamilyId(),
                    anchored.claim().versionNo(),
                    anchored.claim().claimType().dbValue(),
                    anchored.claim().claimText(),
                    anchored.claim().sourceType().dbValue(),
                    anchored.claim().verificationStatus().dbValue(),
                    anchored.claim().confidence(),
                    anchored.identity().apiValue(),
                    anchored.pendingIdentity(),
                    anchored.evidence().stream().map(EvidenceView::from).toList());
        }
    }
}
