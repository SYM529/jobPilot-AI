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

import com.jobpilot.claim.audit.InMemoryClaimAuditLog;
import com.jobpilot.claim.domain.Claim;
import com.jobpilot.claim.domain.ClaimEvidence;
import com.jobpilot.claim.domain.ClaimIds;
import com.jobpilot.claim.domain.ClaimLocator;
import com.jobpilot.claim.domain.EvidenceType;
import com.jobpilot.claim.domain.StatementSource;
import com.jobpilot.claim.repository.ClaimEvidenceRepository.NewEvidence;
import com.jobpilot.claim.repository.InMemoryClaimEvidenceRepository;
import com.jobpilot.claim.repository.InMemoryClaimRepository;
import com.jobpilot.common.api.ApiErrorCode;
import com.jobpilot.common.exception.BusinessException;
import com.jobpilot.resume.domain.ResumeSource;
import com.jobpilot.resume.repository.InMemoryResumeRepository;
import com.jobpilot.resume.repository.InMemoryResumeVersionRepository;

/**
 * 证据定位服务测试（E.5-E）。
 *
 * <p>覆盖：摘录定位正确、历史版本定位、字符区间逐字一致、越界偏移拒绝定位、
 * 历史证据不被当前 Claim 内容覆盖、用户陈述独立来源、失败原因如实、跨用户隔离。
 */
class EvidenceLocationServiceTest {

    private static final long USER = 7L;

    private static final long OTHER = 8L;

    private static final Instant NOW = Instant.parse("2026-11-27T12:00:00Z");

    private static final String RESUME_TEXT =
            "姓名：张三\n专业技能：\n熟悉 Java 与 Spring Boot\n工作经历：\n6 年后端开发经验\n";

    private static final String EXCERPT = "熟悉 Java 与 Spring Boot";

    private InMemoryClaimEvidenceRepository evidence;

    private InMemoryResumeVersionRepository versions;

    private EvidenceLocationService service;

    private ClaimService claimService;

    private String claimId;

    private String evidenceId;

    @BeforeEach
    void setUp() {
        InMemoryClaimRepository claims = new InMemoryClaimRepository();
        claims.setFixedCreatedAt(NOW);
        evidence = new InMemoryClaimEvidenceRepository();
        evidence.setFixedCreatedAt(NOW);
        versions = new InMemoryResumeVersionRepository();
        InMemoryResumeRepository resumes = new InMemoryResumeRepository();
        claimService = new ClaimService(claims, evidence, new InMemoryClaimAuditLog(),
                new ConfiguredClaimFamilyIdentityRegistry(List.of()),
                Clock.fixed(NOW, ZoneOffset.UTC));
        service = new EvidenceLocationService(evidence, claimService, versions, resumes);

        // 建简历 + 版本 + AI 候选（摘录证据），复用 E.5-C 入库链路
        com.jobpilot.resume.domain.Resume resume = resumes.insert(
                new com.jobpilot.resume.repository.ResumeRepository.NewResume(
                        USER, "我的简历", "key", com.jobpilot.resume.domain.ResumeFileType.DOCX,
                        "0".repeat(64), com.jobpilot.resume.domain.ResumeParseStatus.SUCCEEDED));
        var version = versions.create(USER, resume.id(), 1, RESUME_TEXT, ResumeSource.PARSE);
        List<ClaimService.CreatedFact> created = claimService.submitExtractedCandidates(
                USER, List.of(new ClaimService.ExtractedCandidate(
                        com.jobpilot.claim.domain.ClaimType.SKILL, EXCERPT, null, version.id(),
                        EXCERPT, new ClaimLocator(null, 2,
                                RESUME_TEXT.indexOf(EXCERPT),
                                RESUME_TEXT.indexOf(EXCERPT) + EXCERPT.length()))));
        claimId = created.get(0).claimId();
        evidenceId = created.get(0).evidenceId();
    }

    @Test
    @DisplayName("简历摘录定位：版本/简历/偏移/上下文全部来自真实保存的数据")
    void excerptLocationCorrect() {
        EvidenceLocationService.Location location = service.locate(USER, evidenceId);

        assertThat(location.locatable()).isTrue();
        assertThat(location.failureReason()).isNull();
        assertThat(location.resumeVersionId()).isNotNull();
        assertThat(location.versionNo()).isEqualTo(1);
        assertThat(location.resumeTitle()).isEqualTo("我的简历");
        assertThat(location.locator().charStart()).isEqualTo(RESUME_TEXT.indexOf(EXCERPT));
        assertThat(location.locator().charEnd())
                .isEqualTo(RESUME_TEXT.indexOf(EXCERPT) + EXCERPT.length());
        // 上下文窗口：摘录在上下文中的相对切片必须逐字等于证据原文
        assertThat(location.contextText()
                .substring(location.excerptStartInContext(), location.excerptEndInContext()))
                .isEqualTo(EXCERPT);
    }

    @Test
    @DisplayName("历史版本定位：解析版本（v1）与后续 user_edit 版本并存时仍定位 v1")
    void historicalVersionLocationCorrect() {
        // 追加一个 user_edit 新版本；证据仍锚定 v1
        versions.create(USER, versions.findByIdAndUser(
                evidence.findByEvidenceIdAndUserId(evidenceId, USER).orElseThrow()
                        .resumeVersionId(), USER).orElseThrow().resumeId(),
                2, "新的简历内容", ResumeSource.USER_EDIT);

        EvidenceLocationService.Location location = service.locate(USER, evidenceId);

        assertThat(location.locatable()).isTrue();
        assertThat(location.versionNo()).isEqualTo(1);
        assertThat(location.contextText()
                .substring(location.excerptStartInContext(), location.excerptEndInContext()))
                .isEqualTo(EXCERPT);
    }

    @Test
    @DisplayName("字符区间与原文逐字一致（定位基准是证据原文，不是相似搜索）")
    void charRangeMatchesVerbatim() {
        EvidenceLocationService.Location location = service.locate(USER, evidenceId);
        assertThat(location.locator().charEnd() - location.locator().charStart())
                .isEqualTo(location.evidenceText().length());
        assertThat(location.evidenceText()).isEqualTo(EXCERPT);
    }

    @Test
    @DisplayName("越界偏移：拒绝定位并如实报告原因（不猜测、不修正）")
    void outOfRangeOffsetRejected() {
        ClaimEvidence row = evidence.findByEvidenceIdAndUserId(evidenceId, USER).orElseThrow();
        // 写入一条"长度合法但整体越界"的证据（模拟坏数据；end 超出原文长度）
        int contentLength = RESUME_TEXT.length();
        evidence.insert(new NewEvidence(
                USER, row.claimId(), row.claimFamilyId(), row.resumeVersionId(),
                ClaimIds.newEvidenceId(), EvidenceType.RESUME_EXCERPT, EXCERPT,
                new ClaimLocator(null, 1, contentLength - 2, contentLength - 2 + EXCERPT.length()),
                null, null, null, null, null, null,
                ClaimIds.sha256Hex(EXCERPT)));

        String badId = evidence.findByClaim(USER, row.claimId()).stream()
                .filter(item -> !item.evidenceId().equals(evidenceId))
                .findFirst().orElseThrow().evidenceId();

        EvidenceLocationService.Location location = service.locate(USER, badId);
        assertThat(location.locatable()).isFalse();
        assertThat(location.failureReason()).isEqualTo("offset_out_of_range");
    }

    @Test
    @DisplayName("历史快照不被当前 Claim 内容覆盖：修改后定位仍返回原证据")
    void locationUsesStoredEvidenceNotCurrentClaim() {
        claimService.confirm(USER, claimId);
        claimService.modify(USER, claimId, "精通 Java 全栈");

        EvidenceLocationService.Location location = service.locate(USER, evidenceId);

        assertThat(location.evidenceText()).isEqualTo(EXCERPT);
        assertThat(location.locatable()).isTrue();
        assertThat(location.contextText()
                .substring(location.excerptStartInContext(), location.excerptEndInContext()))
                .isEqualTo(EXCERPT);
    }

    @Test
    @DisplayName("用户陈述：无简历锚点（原因如实），Claim 追溯信息完整")
    void userStatementHasNoResumeAnchor() {
        Claim statement = claimService.submitStatement(USER,
                new ClaimService.SubmitStatement(
                        com.jobpilot.claim.domain.ClaimType.SKILL, "掌握 Go 语言"));
        claimService.confirm(USER, statement.claimId());
        String statementEvidenceId = evidence.findByClaim(USER, statement.claimId())
                .get(0).evidenceId();

        EvidenceLocationService.Location location = service.locate(USER, statementEvidenceId);

        assertThat(location.evidenceType()).isEqualTo(EvidenceType.USER_STATEMENT.dbValue());
        assertThat(location.locatable()).isFalse();
        assertThat(location.failureReason()).isEqualTo("user_statement");
        assertThat(location.resumeVersionId()).isNull();
        assertThat(location.locator()).isNull();
        assertThat(location.claimId()).isEqualTo(statement.claimId());
        assertThat(location.verificationStatus()).isEqualTo("verified");
        assertThat(location.statementSource())
                .isEqualTo(StatementSource.REVIEW_QUEUE.dbValue());
        assertThat(location.evidenceText()).isEqualTo("掌握 Go 语言");
    }

    @Test
    @DisplayName("跨用户定位：404 40407（无法探测他人证据）")
    void crossUserLocationIsNotFound() {
        assertThatThrownBy(() -> service.locate(OTHER, evidenceId))
                .isInstanceOf(BusinessException.class)
                .satisfies(ex -> assertThat(((BusinessException) ex).errorCode())
                        .isEqualTo(ApiErrorCode.CLAIM_NOT_FOUND));
    }

    @Test
    @DisplayName("证据不存在：404 40407")
    void unknownEvidenceIsNotFound() {
        assertThatThrownBy(() -> service.locate(USER, "ev_does_not_exist"))
                .isInstanceOf(BusinessException.class)
                .satisfies(ex -> assertThat(((BusinessException) ex).errorCode())
                        .isEqualTo(ApiErrorCode.CLAIM_NOT_FOUND));
    }
}
