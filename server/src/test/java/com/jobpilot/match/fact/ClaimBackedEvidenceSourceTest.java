package com.jobpilot.match.fact;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.time.Instant;
import java.util.List;
import java.util.Optional;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import com.jobpilot.claim.audit.InMemoryClaimAuditLog;
import com.jobpilot.claim.domain.Claim;
import com.jobpilot.claim.domain.ClaimEvidence;
import com.jobpilot.claim.domain.ClaimIds;
import com.jobpilot.claim.domain.ClaimLocator;
import com.jobpilot.claim.domain.ClaimSourceType;
import com.jobpilot.claim.domain.ClaimType;
import com.jobpilot.claim.domain.ClaimVerificationStatus;
import com.jobpilot.claim.domain.EvidenceType;
import com.jobpilot.claim.repository.InMemoryClaimEvidenceRepository;
import com.jobpilot.claim.repository.InMemoryClaimRepository;
import com.jobpilot.claim.service.ClaimService;
import com.jobpilot.claim.service.ConfiguredClaimFamilyIdentityRegistry;
import com.jobpilot.match.domain.EvidenceExcerpt;
import com.jobpilot.resume.domain.Resume;
import com.jobpilot.resume.domain.ResumeFileType;
import com.jobpilot.resume.domain.ResumeParseStatus;
import com.jobpilot.resume.domain.ResumeSource;
import com.jobpilot.resume.domain.ResumeVersion;
import com.jobpilot.resume.repository.ResumeRepository;
import com.jobpilot.resume.repository.ResumeVersionRepository;

/**
 * 事实层证据源测试（E.4-D）。
 *
 * <p>两条最关键的断言：
 * <ul>
 *   <li>只使用<b>已确认</b>的事实，且每条证据都带 claim / evidence 业务标识；</li>
 *   <li>证据文本与简历原文<b>逐字一致</b>，不一致就整份失败——
 *       绝不引用一段"看起来存在"的原文。</li>
 * </ul>
 */
class ClaimBackedEvidenceSourceTest {

    private static final long USER = 7L;

    private static final long RESUME_ID = 1L;

    private static final long VERSION_ID = 11L;

    private static final Instant NOW = Instant.parse("2026-11-27T12:00:00Z");

    private static final String CONTENT = "张三\n6 年 Java 后端开发经验，熟悉 Spring Boot";

    private InMemoryClaimRepository claims;

    private InMemoryClaimEvidenceRepository evidence;

    private ClaimService claimService;

    private ClaimBackedEvidenceSource source;

    @BeforeEach
    void setUp() {
        claims = new InMemoryClaimRepository();
        claims.setFixedCreatedAt(NOW);
        evidence = new InMemoryClaimEvidenceRepository();
        evidence.setFixedCreatedAt(NOW);
        claimService = new ClaimService(claims, evidence, new InMemoryClaimAuditLog(),
                new ConfiguredClaimFamilyIdentityRegistry(List.of()), java.time.Clock.systemUTC());

        ResumeRepository resumes = mock(ResumeRepository.class);
        ResumeVersionRepository versions = mock(ResumeVersionRepository.class);
        when(resumes.findByIdAndUserId(RESUME_ID, USER)).thenReturn(Optional.of(new Resume(
                RESUME_ID, USER, "简历", "users/7/a.pdf", ResumeFileType.PDF, "a".repeat(64),
                ResumeParseStatus.SUCCEEDED, VERSION_ID, NOW, null)));
        when(versions.findByIdAndResumeAndUser(VERSION_ID, RESUME_ID, USER))
                .thenReturn(Optional.of(new ResumeVersion(
                        VERSION_ID, USER, RESUME_ID, 1, CONTENT, ResumeSource.PARSE,
                        "b".repeat(64), NOW)));
        source = new ClaimBackedEvidenceSource(resumes, versions, claimService);
    }

    @Test
    @DisplayName("已确认事实 → 证据带 claimFamilyId/claimId/evidenceId 与 verified 状态")
    void verifiedClaimProducesTraceableExcerpt() {
        Claim claim = seedVerified(0, 12, "ev_1");

        ResumeEvidenceBundle bundle = source.load(USER, RESUME_ID, VERSION_ID);

        assertThat(bundle.excerpts()).hasSize(1);
        EvidenceExcerpt excerpt = bundle.excerpts().get(0);
        assertThat(excerpt.origin()).isEqualTo(EvidenceExcerpt.Origin.CLAIM_EVIDENCE);
        assertThat(excerpt.text()).isEqualTo(CONTENT.substring(0, 12));
        assertThat(excerpt.startOffset()).isZero();
        assertThat(excerpt.endOffset()).isEqualTo(12);
        assertThat(excerpt.claimId()).isEqualTo(claim.claimId());
        assertThat(excerpt.claimFamilyId()).isEqualTo(claim.claimFamilyId());
        assertThat(excerpt.evidenceId()).isEqualTo("ev_1");
        assertThat(excerpt.verificationStatus()).isEqualTo("verified");
    }

    @Test
    @DisplayName("证据文本与原文不一致 → 整份失败（不静默跳过、不引用过期证据）")
    void offsetMismatchFailsClosed() {
        // 证据写下的是另一段文字，却声称自己占据 0..12（长度对得上、内容对不上）
        seedClaimEvidence("c_m1", "cf_m1", ClaimVerificationStatus.VERIFIED,
                "一二三四五六七八九十甲乙", new ClaimLocator(1, 1, 0, 12));

        assertThatThrownBy(() -> source.load(USER, RESUME_ID, VERSION_ID))
                .isInstanceOf(EvidenceSourceException.class)
                .hasMessageContaining("不一致");
    }

    @Test
    @DisplayName("没有已确认事实 → 空证据包（匹配会如实判为'证据不足'）")
    void noVerifiedClaimsYieldsEmptyBundle() {
        seedClaimEvidence("c_n1", "cf_n1", ClaimVerificationStatus.NEEDS_REVIEW,
                CONTENT.substring(0, 12), new ClaimLocator(1, 1, 0, 12));

        ResumeEvidenceBundle bundle = source.load(USER, RESUME_ID, VERSION_ID);

        assertThat(bundle.excerpts()).isEmpty();
        assertThat(bundle.fullText()).isEqualTo(CONTENT);
    }

    @Test
    @DisplayName("身份待定的事实族：即使 verified 也不进入证据包")
    void pendingIdentityIsExcluded() {
        seedClaimEvidence("c_p1", "cf_p1", ClaimVerificationStatus.VERIFIED,
                CONTENT.substring(0, 12), new ClaimLocator(1, 1, 0, 12));
        ClaimService guarded = new ClaimService(claims, evidence, new InMemoryClaimAuditLog(),
                new ConfiguredClaimFamilyIdentityRegistry(List.of("cf_p1")),
                java.time.Clock.systemUTC());

        ResumeRepository resumes = mock(ResumeRepository.class);
        ResumeVersionRepository versions = mock(ResumeVersionRepository.class);
        when(resumes.findByIdAndUserId(RESUME_ID, USER)).thenReturn(Optional.of(new Resume(
                RESUME_ID, USER, "简历", "users/7/a.pdf", ResumeFileType.PDF, "a".repeat(64),
                ResumeParseStatus.SUCCEEDED, VERSION_ID, NOW, null)));
        when(versions.findByIdAndResumeAndUser(VERSION_ID, RESUME_ID, USER))
                .thenReturn(Optional.of(new ResumeVersion(
                        VERSION_ID, USER, RESUME_ID, 1, CONTENT, ResumeSource.PARSE,
                        "b".repeat(64), NOW)));

        ResumeEvidenceBundle bundle =
                new ClaimBackedEvidenceSource(resumes, versions, guarded)
                        .load(USER, RESUME_ID, VERSION_ID);

        assertThat(bundle.excerpts()).isEmpty();
    }

    @Test
    @DisplayName("E.5-A：用户确认的陈述事实 → 证据带业务 ID、无简历锚点（不伪造字符区间）")
    void statementEvidenceHasNoResumeAnchor() {
        Claim created = claimService.submitStatement(USER,
                new com.jobpilot.claim.service.ClaimService.SubmitStatement(
                        com.jobpilot.claim.domain.ClaimType.SKILL, "熟悉 Go 与 Docker"));
        claimService.confirm(USER, created.claimId());

        ResumeEvidenceBundle bundle = source.load(USER, RESUME_ID, VERSION_ID);

        assertThat(bundle.excerpts()).hasSize(1);
        EvidenceExcerpt excerpt = bundle.excerpts().get(0);
        assertThat(excerpt.origin()).isEqualTo(EvidenceExcerpt.Origin.CLAIM_EVIDENCE);
        assertThat(excerpt.text()).isEqualTo("熟悉 Go 与 Docker");
        assertThat(excerpt.startOffset()).isNull();
        assertThat(excerpt.endOffset()).isNull();
        assertThat(excerpt.hasResumeAnchor()).isFalse();
        assertThat(excerpt.claimId()).isEqualTo(created.claimId());
        assertThat(excerpt.verificationStatus()).isEqualTo("verified");
    }

    @Test
    @DisplayName("跨用户：简历不属于当前用户 → resume_not_found（不返回他人数据）")
    void crossUserIsRejected() {
        assertThatThrownBy(() -> source.load(8L, RESUME_ID, VERSION_ID))
                .isInstanceOf(EvidenceSourceException.class)
                .hasMessageContaining("简历");
    }

    // ------------------------------------------------------------------

    private Claim seedVerified(int start, int end, String evidenceId) {
        return seedClaimEvidence("c_v1", "cf_v1", ClaimVerificationStatus.VERIFIED,
                CONTENT.substring(start, end), new ClaimLocator(1, 1, start, end), evidenceId);
    }

    private Claim seedClaimEvidence(
            String claimId, String familyId, ClaimVerificationStatus status,
            String evidenceText, ClaimLocator locator) {
        return seedClaimEvidence(claimId, familyId, status, evidenceText, locator,
                "ev_" + claimId);
    }

    private Claim seedClaimEvidence(
            String claimId, String familyId, ClaimVerificationStatus status,
            String evidenceText, ClaimLocator locator, String evidenceId) {
        String claimText = "6 年 Java 后端开发经验";
        Claim claim = claims.seed(new Claim(1, USER, familyId, claimId, 1, ClaimType.EXPERIENCE,
                claimText, ClaimIds.sha256Hex(claimText), ClaimSourceType.RESUME_PARSED, status,
                null, null, NOW, NOW, null));
        evidence.seed(new ClaimEvidence(1, USER, claim.claimId(), claim.claimFamilyId(),
                VERSION_ID, evidenceId, EvidenceType.RESUME_EXCERPT, evidenceText, locator,
                null, null, null, null, null, null, null, NOW, null));
        return claim;
    }
}
