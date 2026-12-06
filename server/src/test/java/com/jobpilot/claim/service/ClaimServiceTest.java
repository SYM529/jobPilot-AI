package com.jobpilot.claim.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import com.jobpilot.claim.audit.ClaimAuditAction;
import com.jobpilot.claim.audit.InMemoryClaimAuditLog;
import com.jobpilot.claim.domain.Claim;
import com.jobpilot.claim.domain.ClaimEvidence;
import com.jobpilot.claim.domain.ClaimIdentityStatus;
import com.jobpilot.claim.domain.ClaimIds;
import com.jobpilot.claim.domain.ClaimLocator;
import com.jobpilot.claim.domain.ClaimSourceType;
import com.jobpilot.claim.domain.ClaimType;
import com.jobpilot.claim.domain.ClaimVerificationStatus;
import com.jobpilot.claim.domain.EvidenceType;
import com.jobpilot.claim.domain.StatementSource;
import com.jobpilot.claim.repository.InMemoryClaimEvidenceRepository;
import com.jobpilot.claim.repository.InMemoryClaimRepository;
import com.jobpilot.common.api.ApiErrorCode;
import com.jobpilot.common.exception.BusinessException;

/**
 * 事实服务测试（E.4-D）。
 *
 * <p>重点不是"能确认"，而是四条边界：
 * <ul>
 *   <li>AI/用户提交的事实<b>不会自动</b>变成 verified；</li>
 *   <li>没有证据不能确认（42203），确认用户陈述时才生成证据；</li>
 *   <li>身份待定的族连确认都不允许（42204）；</li>
 *   <li>匹配只看到"已确认 + 非身份待定 + 同族最新版本 + 未被替代的证据"。</li>
 * </ul>
 */
class ClaimServiceTest {

    private static final long USER = 7L;

    private static final long OTHER = 8L;

    private static final Instant NOW = Instant.parse("2026-11-27T12:00:00Z");

    private static final String RESUME_TEXT = "张三\n6 年 Java 后端开发经验，熟悉 Spring Boot";

    private InMemoryClaimRepository claims;

    private InMemoryClaimEvidenceRepository evidence;

    private InMemoryClaimAuditLog auditLog;

    private ClaimService service;

    @BeforeEach
    void setUp() {
        claims = new InMemoryClaimRepository();
        claims.setFixedCreatedAt(NOW);
        evidence = new InMemoryClaimEvidenceRepository();
        evidence.setFixedCreatedAt(NOW);
        auditLog = new InMemoryClaimAuditLog();
        service = new ClaimService(claims, evidence, auditLog,
                new ConfiguredClaimFamilyIdentityRegistry(List.of()),
                Clock.fixed(NOW, ZoneOffset.UTC));
    }

    // ------------------------------------------------------------------
    // 提交 / 修改
    // ------------------------------------------------------------------

    @Test
    @DisplayName("提交自述：进入 needs_review、无证据、来源 user_provided")
    void submitCreatesPendingWithoutEvidence() {
        Claim created = service.submitStatement(USER,
                new ClaimService.SubmitStatement(ClaimType.SKILL, "6 年 Java 后端开发经验"));

        assertThat(created.verificationStatus()).isEqualTo(ClaimVerificationStatus.NEEDS_REVIEW);
        assertThat(created.sourceType()).isEqualTo(ClaimSourceType.USER_PROVIDED);
        assertThat(created.versionNo()).isEqualTo(1);
        assertThat(created.confidence()).isNull();
        assertThat(evidence.size()).isZero();
        assertThat(auditLog.size()).isZero();
    }

    @Test
    @DisplayName("重复内容：409 而不是静默插入第二条")
    void duplicateSubmitIsRejected() {
        service.submitStatement(USER, new ClaimService.SubmitStatement(ClaimType.SKILL, "熟悉 Java"));
        assertThatThrownBy(() -> service.submitStatement(USER,
                new ClaimService.SubmitStatement(ClaimType.SKILL, "熟悉 Java")))
                .isInstanceOf(BusinessException.class)
                .satisfies(ex -> assertThat(((BusinessException) ex).errorCode())
                        .isEqualTo(ApiErrorCode.CLAIM_STATE_CONFLICT));
        assertThat(claims.size()).isEqualTo(1);
    }

    @Test
    @DisplayName("修改 = 新版本：旧版保留、新版 needs_review、supersedes 指向旧行")
    void modifyAppendsNewVersion() {
        Claim v1 = service.submitStatement(USER,
                new ClaimService.SubmitStatement(ClaimType.SKILL, "熟悉 Java"));
        Claim v2 = service.modify(USER, v1.claimId(), "熟悉 Java 与 Spring Boot");

        assertThat(v2.versionNo()).isEqualTo(2);
        assertThat(v2.claimFamilyId()).isEqualTo(v1.claimFamilyId());
        assertThat(v2.claimId()).isNotEqualTo(v1.claimId());
        assertThat(v2.supersedesId()).isEqualTo(v1.id());
        assertThat(v2.verificationStatus()).isEqualTo(ClaimVerificationStatus.NEEDS_REVIEW);

        // 旧版本原样保留
        Claim reloadedV1 = claims.findByClaimIdAndUserId(v1.claimId(), USER).orElseThrow();
        assertThat(reloadedV1.claimText()).isEqualTo("熟悉 Java");
        assertThat(reloadedV1.verificationStatus()).isEqualTo(ClaimVerificationStatus.NEEDS_REVIEW);
        assertThat(auditLog.entries()).anyMatch(entry ->
                entry.action() == ClaimAuditAction.CLAIM_MODIFY);
    }

    @Test
    @DisplayName("修改为相同内容：409（不产生无意义的版本）")
    void modifyWithSameTextIsRejected() {
        Claim v1 = service.submitStatement(USER,
                new ClaimService.SubmitStatement(ClaimType.SKILL, "熟悉 Java"));
        assertThatThrownBy(() -> service.modify(USER, v1.claimId(), "熟悉 Java"))
                .isInstanceOf(BusinessException.class)
                .satisfies(ex -> assertThat(((BusinessException) ex).errorCode())
                        .isEqualTo(ApiErrorCode.CLAIM_STATE_CONFLICT));
    }

    // ------------------------------------------------------------------
    // 确认 / 拒绝
    // ------------------------------------------------------------------

    @Test
    @DisplayName("确认用户陈述：先写审计、再建 user_statement 证据（confirmationLogId 指向审计）、最后改状态")
    void confirmStatementCreatesAuditThenEvidence() {
        Claim created = service.submitStatement(USER,
                new ClaimService.SubmitStatement(ClaimType.EXPERIENCE, "6 年 Java 后端开发经验"));

        Claim confirmed = service.confirm(USER, created.claimId());

        assertThat(confirmed.verificationStatus()).isEqualTo(ClaimVerificationStatus.VERIFIED);
        List<ClaimEvidence> rows = evidence.findByClaim(USER, created.claimId());
        assertThat(rows).hasSize(1);
        ClaimEvidence statement = rows.get(0);
        assertThat(statement.evidenceType()).isEqualTo(EvidenceType.USER_STATEMENT);
        assertThat(statement.resumeVersionId()).isNull();
        assertThat(statement.statementSource()).isEqualTo(StatementSource.REVIEW_QUEUE);
        assertThat(statement.evidenceText()).isEqualTo(created.claimText());

        // 顺序：审计 id 必须等于证据的 confirmation_log_id
        assertThat(auditLog.size()).isEqualTo(1);
        assertThat(statement.confirmationLogId()).isEqualTo(auditLog.entries().get(0).id());
        assertThat(auditLog.entries().get(0).action()).isEqualTo(ClaimAuditAction.CLAIM_CONFIRM);
    }

    @Test
    @DisplayName("确认简历类事实：证据必须已存在；确认不新建证据")
    void confirmParsedClaimRequiresExistingEvidence() {
        Claim parsed = seedParsed("c_p1", "cf_p1", 1, ClaimVerificationStatus.NEEDS_REVIEW);
        seedExcerpt(parsed, "ev_p1", 0, 12);

        Claim confirmed = service.confirm(USER, parsed.claimId());

        assertThat(confirmed.verificationStatus()).isEqualTo(ClaimVerificationStatus.VERIFIED);
        assertThat(evidence.size()).isEqualTo(1);
        assertThat(auditLog.size()).isEqualTo(1);
    }

    @Test
    @DisplayName("确认简历类事实但没有证据 → 42203（不得先改状态再补证据）")
    void confirmWithoutEvidenceIsRejected() {
        Claim parsed = seedParsed("c_p2", "cf_p2", 1, ClaimVerificationStatus.NEEDS_REVIEW);

        assertThatThrownBy(() -> service.confirm(USER, parsed.claimId()))
                .isInstanceOf(BusinessException.class)
                .satisfies(ex -> assertThat(((BusinessException) ex).errorCode())
                        .isEqualTo(ApiErrorCode.CLAIM_EVIDENCE_MISSING));
        assertThat(claims.findByClaimIdAndUserId(parsed.claimId(), USER).orElseThrow()
                .verificationStatus()).isEqualTo(ClaimVerificationStatus.NEEDS_REVIEW);
    }

    @Test
    @DisplayName("拒绝：只改状态，永不创建证据")
    void rejectNeverCreatesEvidence() {
        Claim created = service.submitStatement(USER,
                new ClaimService.SubmitStatement(ClaimType.SKILL, "熟悉 Go"));

        Claim rejected = service.reject(USER, created.claimId());

        assertThat(rejected.verificationStatus()).isEqualTo(ClaimVerificationStatus.REJECTED);
        assertThat(evidence.size()).isZero();
        assertThat(auditLog.entries()).anyMatch(entry ->
                entry.action() == ClaimAuditAction.CLAIM_REJECT);
    }

    @Test
    @DisplayName("重复确认 / 已拒绝再确认 → 409 40906")
    void confirmTwiceIsConflict() {
        Claim created = service.submitStatement(USER,
                new ClaimService.SubmitStatement(ClaimType.SKILL, "熟悉 Java"));
        service.confirm(USER, created.claimId());

        assertThatThrownBy(() -> service.confirm(USER, created.claimId()))
                .isInstanceOf(BusinessException.class)
                .satisfies(ex -> assertThat(((BusinessException) ex).errorCode())
                        .isEqualTo(ApiErrorCode.CLAIM_STATE_CONFLICT));
    }

    @Test
    @DisplayName("身份待定：确认与修改都被拒绝（42204），即使状态是 needs_review")
    void pendingIdentityBlocksConfirmAndModify() {
        Claim created = service.submitStatement(USER,
                new ClaimService.SubmitStatement(ClaimType.SKILL, "熟悉 Java"));
        ClaimService guarded = new ClaimService(claims, evidence, auditLog,
                new ConfiguredClaimFamilyIdentityRegistry(List.of(created.claimFamilyId())),
                Clock.fixed(NOW, ZoneOffset.UTC));

        assertThatThrownBy(() -> guarded.confirm(USER, created.claimId()))
                .isInstanceOf(BusinessException.class)
                .satisfies(ex -> assertThat(((BusinessException) ex).errorCode())
                        .isEqualTo(ApiErrorCode.CLAIM_IDENTITY_PENDING));
        assertThatThrownBy(() -> guarded.modify(USER, created.claimId(), "熟悉 Java 8"))
                .isInstanceOf(BusinessException.class)
                .satisfies(ex -> assertThat(((BusinessException) ex).errorCode())
                        .isEqualTo(ApiErrorCode.CLAIM_IDENTITY_PENDING));
    }

    @Test
    @DisplayName("跨用户：他人 claimId 一律 404（不泄露是否存在）")
    void crossUserIsNotFound() {
        Claim created = service.submitStatement(USER,
                new ClaimService.SubmitStatement(ClaimType.SKILL, "熟悉 Java"));

        assertThatThrownBy(() -> service.detail(OTHER, created.claimId()))
                .isInstanceOf(BusinessException.class)
                .satisfies(ex -> assertThat(((BusinessException) ex).errorCode())
                        .isEqualTo(ApiErrorCode.CLAIM_NOT_FOUND));
        assertThatThrownBy(() -> service.confirm(OTHER, created.claimId()))
                .isInstanceOf(BusinessException.class)
                .satisfies(ex -> assertThat(((BusinessException) ex).errorCode())
                        .isEqualTo(ApiErrorCode.CLAIM_NOT_FOUND));
    }

    // ------------------------------------------------------------------
    // 匹配用事实
    // ------------------------------------------------------------------

    @Test
    @DisplayName("匹配准入：只取 verified + 未替代证据；needs_review 与旧版本被排除")
    void factsForResumeVersionFilters() {
        // 已确认 + 证据
        Claim verified = seedParsed("c_v1", "cf_v1", 1, ClaimVerificationStatus.VERIFIED);
        seedExcerpt(verified, "ev_v1", 0, 12);
        // 待确认 + 证据（不得进入）
        Claim pending = seedParsed("c_n1", "cf_n1", 1, ClaimVerificationStatus.NEEDS_REVIEW);
        seedExcerpt(pending, "ev_n1", 13, 30);
        // 同一 family 的旧版本（verified，但有更新版本）→ 排除
        Claim oldVersion = seedParsed("c_o1", "cf_o1", 1, ClaimVerificationStatus.VERIFIED);
        seedExcerpt(oldVersion, "ev_o1", 0, 12);
        Claim newVersion = seedParsed("c_o2", "cf_o1", 2, ClaimVerificationStatus.NEEDS_REVIEW, 1L);
        seedExcerpt(newVersion, "ev_o2", 0, 12);
        // 证据已被替代 → 排除
        Claim supersededEvidence = seedParsed("c_s1", "cf_s1", 1, ClaimVerificationStatus.VERIFIED);
        evidence.seed(new ClaimEvidence(1, USER, supersededEvidence.claimId(),
                supersededEvidence.claimFamilyId(), 11L, "ev_s1", EvidenceType.RESUME_EXCERPT,
                "6 年 Java 后端开发经验", new ClaimLocator(1, 1, 0, 15), null, null, null,
                null, null, null, null, NOW, "ev_s2"));

        List<ClaimService.AdmittedFact> facts = service.factsForResumeVersion(USER, 11L);

        assertThat(facts).extracting(fact -> fact.claim().claimId())
                .containsExactly("c_v1");
    }

    @Test
    @DisplayName("匹配准入：身份待定的族整体消失（即使 verified 且有证据）")
    void pendingIdentityExcludedFromFacts() {
        Claim verified = seedParsed("c_x1", "cf_x1", 1, ClaimVerificationStatus.VERIFIED);
        seedExcerpt(verified, "ev_x1", 0, 12);
        ClaimService guarded = new ClaimService(claims, evidence, auditLog,
                new ConfiguredClaimFamilyIdentityRegistry(List.of("cf_x1")),
                Clock.fixed(NOW, ZoneOffset.UTC));

        assertThat(guarded.factsForResumeVersion(USER, 11L)).isEmpty();
    }

    @Test
    @DisplayName("无任何证据 → 空结果（不是异常）：匹配会因此判为'证据不足'")
    void noEvidenceReturnsEmpty() {
        assertThat(service.factsForResumeVersion(USER, 11L)).isEmpty();
    }

    // ------------------------------------------------------------------
    // E.5-A / D-1 方案 A：同族只消费最新版本，不回退
    // ------------------------------------------------------------------

    @Test
    @DisplayName("D-1：最新版本 needs_review → 整族缺席，不回退消费旧的 verified 版本")
    void latestNeedsReview_noFallbackToOldVerified() {
        Claim v1 = seedParsed("c_d1", "cf_d1", 1, ClaimVerificationStatus.VERIFIED);
        seedExcerpt(v1, "ev_d1", 0, 15);
        // 用户修改 → v2（needs_review），同族最新版本不再是 verified
        Claim v2 = service.modify(USER, v1.claimId(), "8 年 Java 后端开发经验");

        List<ClaimService.AdmittedFact> facts = service.factsForResumeVersion(USER, 11L);

        assertThat(facts).extracting(fact -> fact.claim().claimId())
                .doesNotContain(v1.claimId(), v2.claimId())
                .as("最新版本未确认时，旧 verified 版本不得回退消费");
    }

    @Test
    @DisplayName("D-1：最新版本 rejected → 同样不回退消费旧 verified 版本")
    void latestRejected_noFallbackToOldVerified() {
        Claim v1 = seedParsed("c_d2", "cf_d2", 1, ClaimVerificationStatus.VERIFIED);
        seedExcerpt(v1, "ev_d2", 0, 15);
        Claim v2 = service.modify(USER, v1.claimId(), "8 年 Java 后端开发经验");
        service.reject(USER, v2.claimId());

        List<ClaimService.AdmittedFact> facts = service.factsForResumeVersion(USER, 11L);

        assertThat(facts).extracting(fact -> fact.claim().claimId())
                .doesNotContain(v1.claimId(), v2.claimId());
    }

    @Test
    @DisplayName("D-1：最新版本 verified 后恢复消费（且是 v2 本身，不是旧版）")
    void latestVerified_isConsumed() {
        Claim v1 = seedParsed("c_d3", "cf_d3", 1, ClaimVerificationStatus.VERIFIED);
        seedExcerpt(v1, "ev_d3", 0, 15);
        Claim v2 = service.modify(USER, v1.claimId(), "8 年 Java 后端开发经验");
        Claim confirmed = service.confirm(USER, v2.claimId());

        List<ClaimService.AdmittedFact> facts = service.factsForResumeVersion(USER, 11L);

        assertThat(facts).extracting(fact -> fact.claim().claimId())
                .containsExactly(confirmed.claimId());
        assertThat(facts.get(0).evidence())
                .extracting(row -> row.evidenceType())
                .containsExactly(EvidenceType.USER_STATEMENT);
    }

    @Test
    @DisplayName("E.5-A 闭环：用户手动确认的陈述事实参与匹配（不锚定简历版本）")
    void statementFactsParticipate() {
        Claim created = service.submitStatement(USER,
                new ClaimService.SubmitStatement(ClaimType.SKILL, "熟悉 Go 与 Docker"));
        service.confirm(USER, created.claimId());

        List<ClaimService.AdmittedFact> facts = service.factsForResumeVersion(USER, 11L);

        assertThat(facts).extracting(fact -> fact.claim().claimId())
                .containsExactly(created.claimId());
        assertThat(facts.get(0).evidence().get(0).evidenceType())
                .isEqualTo(EvidenceType.USER_STATEMENT);
    }

    @Test
    @DisplayName("租户隔离（陈述事实）：他人确认的事实不出现在我的匹配里")
    void statementFactsAreTenantScoped() {
        Claim created = service.submitStatement(USER,
                new ClaimService.SubmitStatement(ClaimType.SKILL, "熟悉 Go 与 Docker"));
        service.confirm(USER, created.claimId());

        assertThat(service.factsForResumeVersion(OTHER, 11L)).isEmpty();
    }

    // ------------------------------------------------------------------
    // E.12 / E12-5：某简历版本锚定的事实与证据
    // ------------------------------------------------------------------

    @Test
    @DisplayName("E12-5：只返回证据锚定在指定版本上的事实（其他版本的事实不混入）")
    void claimsForResumeVersion_onlyAnchoredToThatVersion() {
        Claim onVersion11 = seedParsed("cl_v11", "cf_v11", 1, ClaimVerificationStatus.VERIFIED);
        seedExcerpt(onVersion11, "ev_v11", 0, 6);
        Claim onVersion12 = seedParsed("cl_v12", "cf_v12", 1, ClaimVerificationStatus.VERIFIED);
        evidence.seed(new ClaimEvidence(1, USER, onVersion12.claimId(), onVersion12.claimFamilyId(),
                12L, "ev_v12", EvidenceType.RESUME_EXCERPT, RESUME_TEXT.substring(0, 6),
                new ClaimLocator(1, 1, 0, 6), null, null, null,
                null, null, null, null, NOW, null));

        List<ClaimService.AnchoredClaim> anchored = service.claimsForResumeVersion(USER, 11L);

        assertThat(anchored).hasSize(1);
        assertThat(anchored.get(0).claim().claimId()).isEqualTo("cl_v11");
        assertThat(anchored.get(0).evidence()).hasSize(1);
        assertThat(anchored.get(0).evidence().get(0).evidenceId()).isEqualTo("ev_v11");
        // 证据必须带着它锚定的版本，前端据此回原文核对
        assertThat(anchored.get(0).evidence().get(0).resumeVersionId()).isEqualTo(11L);
        assertThat(anchored.get(0).pendingIdentity()).isFalse();
    }

    @Test
    @DisplayName("E12-5：已被替代的证据不再计入（历史证据只用于追溯，不代表该版本当前支撑的事实）")
    void claimsForResumeVersion_excludesSupersededEvidence() {
        Claim claim = seedParsed("cl_sup", "cf_sup", 1, ClaimVerificationStatus.VERIFIED);
        seedExcerpt(claim, "ev_old", 0, 6);
        evidence.markSuperseded(USER, "ev_old", "ev_new");

        assertThat(service.claimsForResumeVersion(USER, 11L)).isEmpty();
    }

    @Test
    @DisplayName("E12-5：同一事实在同一版本上的多条证据合并为一条记录（不重复计数）")
    void claimsForResumeVersion_groupsEvidenceByClaim() {
        Claim claim = seedParsed("cl_multi", "cf_multi", 1, ClaimVerificationStatus.VERIFIED);
        seedExcerpt(claim, "ev_a", 0, 6);
        seedExcerpt(claim, "ev_b", 8, 14);

        List<ClaimService.AnchoredClaim> anchored = service.claimsForResumeVersion(USER, 11L);

        assertThat(anchored).hasSize(1);
        assertThat(anchored.get(0).evidence()).hasSize(2);
    }

    @Test
    @DisplayName("E12-5：跨用户查询返回空（证据表的 user_id 是唯一隔离键）")
    void claimsForResumeVersion_isTenantScoped() {
        Claim claim = seedParsed("cl_tenant", "cf_tenant", 1, ClaimVerificationStatus.VERIFIED);
        seedExcerpt(claim, "ev_tenant", 0, 6);

        assertThat(service.claimsForResumeVersion(OTHER, 11L)).isEmpty();
        assertThat(service.claimsForResumeVersion(USER, 11L)).hasSize(1);
    }

    @Test
    @DisplayName("E12-5：身份待定的族必须被标记（页面不得显示成已验证事实）")
    void claimsForResumeVersion_flagsPendingIdentity() {
        Claim claim = seedParsed("cl_pending", "cf_pending", 1, ClaimVerificationStatus.VERIFIED);
        seedExcerpt(claim, "ev_pending", 0, 6);
        ClaimService pendingService = new ClaimService(claims, evidence, auditLog,
                new ConfiguredClaimFamilyIdentityRegistry(List.of("cf_pending")),
                Clock.fixed(NOW, ZoneOffset.UTC));

        List<ClaimService.AnchoredClaim> anchored =
                pendingService.claimsForResumeVersion(USER, 11L);

        assertThat(anchored).hasSize(1);
        assertThat(anchored.get(0).pendingIdentity()).isTrue();
        // 状态字段本身仍是 verified（事实没被篡改），但待定标记让消费方必须区别对待
        assertThat(anchored.get(0).claim().verificationStatus())
                .isEqualTo(ClaimVerificationStatus.VERIFIED);
    }

    @Test
    @DisplayName("E12-5：非法参数立即失败（userId / resumeVersionId 必须为正）")
    void claimsForResumeVersion_rejectsNonPositiveIds() {
        assertThatThrownBy(() -> service.claimsForResumeVersion(0L, 11L))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> service.claimsForResumeVersion(USER, 0L))
                .isInstanceOf(IllegalArgumentException.class);
    }

    // ------------------------------------------------------------------
    // E.13：身份状态标注与身份待定工作区
    // ------------------------------------------------------------------

    @Test
    @DisplayName("E13-1：identityOf 只按配置判定，未列出的族一律已确认（不按内容推断）")
    void identityOfFollowsRegistryOnly() {
        assertThat(service.identityOf(USER, "cf_not_listed"))
                .isEqualTo(ClaimIdentityStatus.CONFIRMED);

        ClaimService pendingService = pendingService("cf_pending");
        assertThat(pendingService.identityOf(USER, "cf_pending"))
                .isEqualTo(ClaimIdentityStatus.PENDING_IDENTITY);
        // 文本/置信度都不参与判定：同一个族对任何事实都是待定
        assertThat(pendingService.identityOf(USER, "cf_other"))
                .isEqualTo(ClaimIdentityStatus.CONFIRMED);
    }

    @Test
    @DisplayName("E13-5：作用域条目只对指定 userId 生效")
    void identityOfHonoursScopedEntries() {
        ClaimService scoped = new ClaimService(claims, evidence, auditLog,
                new ConfiguredClaimFamilyIdentityRegistry(List.of(USER + ":cf_scoped")),
                Clock.fixed(NOW, ZoneOffset.UTC));

        assertThat(scoped.identityOf(USER, "cf_scoped"))
                .isEqualTo(ClaimIdentityStatus.PENDING_IDENTITY);
        assertThat(scoped.identityOf(OTHER, "cf_scoped"))
                .isEqualTo(ClaimIdentityStatus.CONFIRMED);
    }

    @Test
    @DisplayName("E13-5：工作区每族只返回最新未删除版本，并严格按用户隔离")
    void pendingIdentityClaimsReturnsLatestPerFamilyAndIsTenantScoped() {
        Claim v1 = seedParsed("cl_pa_v1", "cf_pending_a", 1, ClaimVerificationStatus.NEEDS_REVIEW);
        Claim v2 = seedParsed("cl_pa_v2", "cf_pending_a", 2,
                ClaimVerificationStatus.NEEDS_REVIEW, v1.id());
        seedParsed("cl_pb_v1", "cf_pending_b", 1, ClaimVerificationStatus.NEEDS_REVIEW);
        claims.seed(new Claim(1, OTHER, "cf_pending_a", "cl_other_pa", 1,
                ClaimType.EXPERIENCE, "他人的待核实内容",
                ClaimIds.sha256Hex("他人的待核实内容"), ClaimSourceType.RESUME_PARSED,
                ClaimVerificationStatus.NEEDS_REVIEW, null, null, NOW, NOW, null));

        ClaimService pendingService = pendingService("cf_pending_a", "cf_pending_b");

        List<Claim> mine = pendingService.pendingIdentityClaims(USER);
        assertThat(mine).hasSize(2);
        assertThat(mine).extracting(Claim::claimId)
                .containsExactlyInAnyOrder(v2.claimId(), "cl_pb_v1");
        // 旧版本不出现在工作区（历史版本属于追溯，不是"当前待定"）
        assertThat(mine).extracting(Claim::claimId).doesNotContain(v1.claimId());

        List<Claim> others = pendingService.pendingIdentityClaims(OTHER);
        assertThat(others).hasSize(1);
        assertThat(others.get(0).claimFamilyId()).isEqualTo("cf_pending_a");
        assertThat(others.get(0).userId()).isEqualTo(OTHER);
    }

    @Test
    @DisplayName("E13-5：未配置待定族时工作区为空（不是把全部事实倒出来）")
    void pendingIdentityClaimsEmptyWithoutConfiguration() {
        seedParsed("cl_any_v1", "cf_any", 1, ClaimVerificationStatus.NEEDS_REVIEW);

        assertThat(service.pendingIdentityClaims(USER)).isEmpty();
    }

    @Test
    @DisplayName("E13-5：软删除的待定事实不出现在工作区")
    void pendingIdentityClaimsSkipsDeleted() {
        String text = "已删除的待核实内容";
        claims.seed(new Claim(1, USER, "cf_pending_deleted", "cl_deleted", 1,
                ClaimType.SKILL, text, ClaimIds.sha256Hex(text), ClaimSourceType.RESUME_PARSED,
                ClaimVerificationStatus.NEEDS_REVIEW, null, null, NOW, NOW, NOW));

        assertThat(pendingService("cf_pending_deleted").pendingIdentityClaims(USER)).isEmpty();
    }

    /** 构造带指定待定族的服务（配置是唯一身份来源，测试不绕过它）。 */
    private ClaimService pendingService(String... families) {
        return new ClaimService(claims, evidence, auditLog,
                new ConfiguredClaimFamilyIdentityRegistry(List.of(families)),
                Clock.fixed(NOW, ZoneOffset.UTC));
    }

    // ------------------------------------------------------------------

    private Claim seedParsed(
            String claimId, String familyId, int versionNo, ClaimVerificationStatus status) {
        return seedParsed(claimId, familyId, versionNo, status, null);
    }

    private Claim seedParsed(
            String claimId, String familyId, int versionNo,
            ClaimVerificationStatus status, Long supersedesId) {
        String text = "6 年 Java 后端开发经验";
        return claims.seed(new Claim(1, USER, familyId, claimId, versionNo, ClaimType.EXPERIENCE,
                text, ClaimIds.sha256Hex(text), ClaimSourceType.RESUME_PARSED, status,
                null, supersedesId, NOW, NOW, null));
    }

    private void seedExcerpt(Claim claim, String evidenceId, int start, int end) {
        String snippet = RESUME_TEXT.substring(start, end);
        evidence.seed(new ClaimEvidence(1, USER, claim.claimId(), claim.claimFamilyId(),
                11L, evidenceId, EvidenceType.RESUME_EXCERPT, snippet,
                new ClaimLocator(1, 1, start, end), null, null, null,
                null, null, null, null, NOW, null));
    }
}
