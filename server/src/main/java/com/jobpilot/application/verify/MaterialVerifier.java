package com.jobpilot.application.verify;

import java.time.Clock;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import com.jobpilot.application.domain.ApplicationVersion;
import com.jobpilot.application.domain.ApplicationVersionKind;
import com.jobpilot.application.domain.GenerationClaimRef;
import com.jobpilot.application.repository.ApplicationVersionRepository;
import com.jobpilot.application.repository.GenerationClaimRefRepository;
import com.jobpilot.claim.domain.ClaimEvidence;
import com.jobpilot.claim.service.ClaimService;

/**
 * 材料核验服务（phase-d-claims-verifier §3）：独立只读复核。
 *
 * <h2>双阶段</h2>
 * <ol>
 *   <li><b>程序检查</b>（本类，确定性代码）：引用存在性与租户归属、
 *       pending_identity、verified 状态、当前有效证据、引用证据存在、
 *       Claim 原文逐字出现在正文、事实行数字白名单、待补充占位；</li>
 *   <li><b>语义审查</b>（{@link SemanticReviewer}）：默认 {@link StructuralSemanticReviewer}
 *       以结构约束替代；配置 {@code app.verification.semantic-reviewer=llm} 时改用
 *       {@link LlmSemanticReviewer} 调用内部 T6（模型未配置/不可用时返回 UNCERTAIN，
 *       不自动放行）。</li>
 * </ol>
 *
 * <h2>三态</h2>
 * <ul>
 *   <li>errors 非空或语义 must_fix → {@link VerificationStatus#FAILED}；</li>
 *   <li>unverified / warnings / 语义 uncertain|minor → {@link VerificationStatus#NEEDS_REVIEW}；</li>
 *   <li>其余 → {@link VerificationStatus#PASSED}。</li>
 * </ul>
 *
 * <h2>边界</h2>
 * <ul>
 *   <li><b>只读</b>：不修改 Claim、不写审批、不改变版本状态；</li>
 *   <li><b>跨用户即失败</b>：引用查询全部带 userId，查不到的 Claim 视为不存在/跨用户，
 *       直接记 error（不泄露存在性）；</li>
 *   <li><b>不解析最新内容冒充历史</b>：引用取该版本的快照，Claim 内容取当前版本，
 *       历史版本被后续修改时以现状核验并如实报告；</li>
 *   <li><b>明确的当前限制</b>：雇主/职位/学历/证书的语义一致性暂由
 *       "Claim 原文逐字出现"覆盖；真实 LLM 语义审查留在 {@link SemanticReviewer} 扩展点。</li>
 * </ul>
 */
public class MaterialVerifier {

    /** 数字 token：整数 / 小数 / 百分比（覆盖数字夸大、日期年份改动）。 */
    private static final Pattern NUMBER = Pattern.compile("\\d+(?:\\.\\d+)?%?");

    private static final String BULLET_PREFIX = "- ";

    private static final String PLACEHOLDER_MARK = "（待补充";

    private static final int ABBREVIATE_LENGTH = 40;

    private final ApplicationVersionRepository versions;

    private final GenerationClaimRefRepository refs;

    private final ClaimService claims;

    private final SemanticReviewer semanticReviewer;

    private final Clock clock;

    public MaterialVerifier(
            ApplicationVersionRepository versions,
            GenerationClaimRefRepository refs,
            ClaimService claims,
            SemanticReviewer semanticReviewer,
            Clock clock) {
        this.versions = Objects.requireNonNull(versions, "versions 不能为 null");
        this.refs = Objects.requireNonNull(refs, "refs 不能为 null");
        this.claims = Objects.requireNonNull(claims, "claims 不能为 null");
        this.semanticReviewer = Objects.requireNonNull(
                semanticReviewer, "semanticReviewer 不能为 null");
        this.clock = Objects.requireNonNull(clock, "clock 不能为 null");
    }

    /**
     * 核验指定版本。
     *
     * @throws com.jobpilot.common.exception.BusinessException 申请/版本不存在或不属于
     *         当前用户（40409 / 40410）
     */
    public VerificationReport verify(long userId, long applicationId, long versionId) {
        ApplicationVersion version = versions.findVersion(userId, applicationId, versionId);
        List<GenerationClaimRef> refs = this.refs.findRefs(userId, versionId);
        List<String> claimIds = refs.stream()
                .map(GenerationClaimRef::claimId)
                .distinct()
                .toList();
        List<ClaimService.TraceItem> traceItems = claims.claimTrace(userId, claimIds);
        return evaluate(userId, version, refs, traceItems);
    }

    /** 纯函数式核验（便于测试）：不读仓储，只依据给定版本、引用快照与追溯项。 */
    VerificationReport evaluate(
            long userId,
            ApplicationVersion version,
            List<GenerationClaimRef> refs,
            List<ClaimService.TraceItem> traceItems) {
        Objects.requireNonNull(version, "version 不能为 null");
        List<GenerationClaimRef> safeRefs = refs == null ? List.of() : refs;
        List<ClaimService.TraceItem> safeTrace = traceItems == null ? List.of() : traceItems;

        List<String> errors = new ArrayList<>();
        List<String> warnings = new ArrayList<>();
        Set<String> unverified = new LinkedHashSet<>();

        Map<String, ClaimService.TraceItem> byClaimId = new LinkedHashMap<>();
        Set<String> allowedNumbers = new LinkedHashSet<>();
        for (ClaimService.TraceItem item : safeTrace) {
            byClaimId.put(item.claim().claimId(), item);
            collectNumbers(allowedNumbers, item.claim().claimText());
            for (ClaimEvidence evidence : item.evidence()) {
                collectNumbers(allowedNumbers, evidence.evidenceText());
            }
        }

        if (version.content().isBlank()) {
            errors.add("材料正文为空，无法核验");
        }

        // A1 引用完整性 / 租户归属 / 状态 / 证据 / 原文逐字
        for (GenerationClaimRef ref : safeRefs) {
            ClaimService.TraceItem item = byClaimId.get(ref.claimId());
            if (item == null) {
                errors.add("引用 " + ref.claimId()
                        + "：Claim 不存在、已删除或不属于当前用户（跨用户引用一律失败）");
                continue;
            }
            if (item.pendingIdentity()) {
                errors.add("引用 " + ref.claimId()
                        + "：所属事实族身份待定（pending_identity），不得作为已确认事实引用");
            }
            if (!item.claim().isVerified()) {
                errors.add("引用 " + ref.claimId() + "：Claim 验证状态为 "
                        + item.claim().verificationStatus().dbValue() + "，不得用于生成");
            }
            if (item.evidence().isEmpty()) {
                errors.add("引用 " + ref.claimId() + "：Claim 没有任何当前有效证据");
            }
            if (ref.evidenceId() != null && item.evidence().stream()
                    .noneMatch(evidence -> ref.evidenceId().equals(evidence.evidenceId()))) {
                errors.add("引用 " + ref.claimId() + "：所指证据 " + ref.evidenceId()
                        + " 不存在、已被替代或不属于该 Claim");
            }
            if (!version.content().contains(item.claim().claimText())) {
                errors.add("引用 " + ref.claimId() + "：Claim 原文未逐字出现在正文中，"
                        + "疑似改写/夸大（" + abbreviate(item.claim().claimText()) + "）");
            }
        }

        if (safeRefs.isEmpty()) {
            warnings.add("该版本没有引用快照：所有事实行都无法追溯，需人工确认");
        }

        // A2 事实行：引用覆盖 + 数字白名单 + 占位提示
        boolean greeting = version.kind() == ApplicationVersionKind.GREETING;
        List<String> lines = version.content().lines().toList();
        for (int index = 0; index < lines.size(); index++) {
            String line = lines.get(index).strip();
            int lineNo = index + 1;
            if (line.contains(PLACEHOLDER_MARK)) {
                warnings.add("第 " + lineNo + " 行存在待补充占位：" + abbreviate(line));
                continue;
            }
            if (greeting || !line.startsWith(BULLET_PREFIX)) {
                continue;
            }
            String fact = line.substring(BULLET_PREFIX.length()).strip();
            if (fact.isEmpty()) {
                continue;
            }
            if (!isReferenced(fact, safeRefs, byClaimId)) {
                unverified.add(fact);
            }
            checkNumbers(errors, allowedNumbers, fact, lineNo);
        }

        boolean hasUnverified = !unverified.isEmpty();
        VerificationReport.SemanticReview semantic = semanticReviewer.review(
                userId, version, safeRefs, safeTrace, hasUnverified);

        VerificationStatus status = resolveStatus(errors, warnings, unverified, semantic);
        return new VerificationReport(
                status,
                version.applicationId(),
                version.id(),
                version.versionNo(),
                version.kind().dbValue(),
                version.contentHash(),
                new VerificationReport.ProgramCheck(errors, warnings, List.copyOf(unverified)),
                semantic,
                clock.instant());
    }

    private static boolean isReferenced(
            String fact,
            List<GenerationClaimRef> refs,
            Map<String, ClaimService.TraceItem> byClaimId) {
        for (GenerationClaimRef ref : refs) {
            ClaimService.TraceItem item = byClaimId.get(ref.claimId());
            if (item != null && fact.contains(item.claim().claimText())) {
                return true;
            }
        }
        return false;
    }

    private static void checkNumbers(
            List<String> errors, Set<String> allowedNumbers, String fact, int lineNo) {
        Matcher matcher = NUMBER.matcher(fact);
        while (matcher.find()) {
            String token = matcher.group();
            if (!allowedNumbers.contains(token)) {
                errors.add("第 " + lineNo + " 行数字 \"" + token
                        + "\" 未在引用事实/证据中出现（数字夸大或新增）");
            }
        }
    }

    private static void collectNumbers(Set<String> target, String text) {
        if (text == null || text.isEmpty()) {
            return;
        }
        Matcher matcher = NUMBER.matcher(text);
        while (matcher.find()) {
            target.add(matcher.group());
        }
    }

    private static VerificationStatus resolveStatus(
            List<String> errors,
            List<String> warnings,
            Set<String> unverified,
            VerificationReport.SemanticReview semantic) {
        boolean semanticMustFix =
                semantic.status() == VerificationReport.SemanticReviewStatus.MUST_FIX;
        if (!errors.isEmpty() || semanticMustFix) {
            return VerificationStatus.FAILED;
        }
        boolean semanticNeedsReview =
                semantic.status() == VerificationReport.SemanticReviewStatus.UNCERTAIN
                || semantic.status() == VerificationReport.SemanticReviewStatus.MINOR_ISSUES;
        if (!unverified.isEmpty() || !warnings.isEmpty() || semanticNeedsReview) {
            return VerificationStatus.NEEDS_REVIEW;
        }
        return VerificationStatus.PASSED;
    }

    private static String abbreviate(String text) {
        if (text == null) {
            return "";
        }
        return text.length() <= ABBREVIATE_LENGTH
                ? text : text.substring(0, ABBREVIATE_LENGTH) + "…";
    }
}
