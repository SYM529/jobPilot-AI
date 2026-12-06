package com.jobpilot.claim.domain;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Instant;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * 证据领域约束（E.4-D）：类型与字段的强制关系，以及"历史不可覆盖"。
 */
class ClaimEvidenceTest {

    private static final Instant NOW = Instant.parse("2026-11-27T10:00:00Z");

    private static final String TEXT = "6 年 Java 后端开发经验";

    @Test
    @DisplayName("resume_excerpt：必须绑定版本 + locator，且不得有确认记录")
    void excerptRules() {
        ClaimEvidence ok = excerpt(11L, new ClaimLocator(1, 2, 0, TEXT.length()), null);
        assertThat(ok.isCurrent()).isTrue();

        assertThatThrownBy(() -> excerpt(null, new ClaimLocator(1, 1, 0, TEXT.length()), null))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("resumeVersionId");
        assertThatThrownBy(() -> excerpt(11L, null, null))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("locator");
        assertThatThrownBy(() -> excerpt(11L, new ClaimLocator(1, 1, 0, TEXT.length()), 5L))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("confirmationLogId");
    }

    @Test
    @DisplayName("locator 区间长度必须与证据文本一致（逐字片段）")
    void locatorLengthMustMatchText() {
        assertThatThrownBy(() -> excerpt(11L, new ClaimLocator(1, 1, 0, TEXT.length() - 1), null))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("区间长度");
    }

    @Test
    @DisplayName("user_statement：不得绑定版本、必须有确认记录与来源")
    void statementRules() {
        ClaimEvidence ok = statement(9L, StatementSource.REVIEW_QUEUE);
        assertThat(ok.evidenceType()).isEqualTo(EvidenceType.USER_STATEMENT);

        assertThatThrownBy(() -> statement(null, StatementSource.REVIEW_QUEUE))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("确认记录");
        assertThatThrownBy(() -> statement(9L, null))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("statement_source");

        assertThatThrownBy(() -> new ClaimEvidence(1, 7, "c_1_v1", "cf_1", 11L, "ev_1",
                EvidenceType.USER_STATEMENT, TEXT, null, StatementSource.REVIEW_QUEUE,
                NOW, 9L, null, null, null, null, NOW, null))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("不得绑定简历版本");
    }

    @Test
    @DisplayName("supporting_doc：必须有 doc_key")
    void supportingDocNeedsKey() {
        assertThatThrownBy(() -> new ClaimEvidence(1, 7, "c_1_v1", "cf_1", null, "ev_1",
                EvidenceType.SUPPORTING_DOC, TEXT, null, null, NOW, null, null, null,
                null, null, NOW, null))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("doc_key");
        assertThat(new ClaimEvidence(1, 7, "c_1_v1", "cf_1", null, "ev_1",
                EvidenceType.SUPPORTING_DOC, TEXT, null, null, NOW, null, "docs/a.pdf", 1,
                null, null, NOW, null).docKey()).isEqualTo("docs/a.pdf");
    }

    @Test
    @DisplayName("禁止自指替代；被替代即非当前证据")
    void supersedeRules() {
        assertThatThrownBy(() -> new ClaimEvidence(1, 7, "c_1_v1", "cf_1", 11L, "ev_1",
                EvidenceType.RESUME_EXCERPT, TEXT, new ClaimLocator(1, 1, 0, TEXT.length()),
                null, NOW, null, null, null, null, null, NOW, "ev_1"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("自指");

        ClaimEvidence superseded = new ClaimEvidence(1, 7, "c_1_v1", "cf_1", 11L, "ev_1",
                EvidenceType.RESUME_EXCERPT, TEXT, new ClaimLocator(1, 1, 0, TEXT.length()),
                null, NOW, null, null, null, null, null, NOW, "ev_2");
        assertThat(superseded.isCurrent()).isFalse();
        assertThat(superseded.isSuperseded()).isTrue();
    }

    // ------------------------------------------------------------------

    private static ClaimEvidence excerpt(Long resumeVersionId, ClaimLocator locator, Long logId) {
        return new ClaimEvidence(1, 7, "c_1_v1", "cf_1", resumeVersionId, "ev_1",
                EvidenceType.RESUME_EXCERPT, TEXT, locator, null, null, logId,
                null, null, null, null, NOW, null);
    }

    private static ClaimEvidence statement(Long logId, StatementSource source) {
        return new ClaimEvidence(1, 7, "c_1_v1", "cf_1", null, "ev_2",
                EvidenceType.USER_STATEMENT, TEXT, null, source, NOW, logId,
                null, null, null, null, NOW, null);
    }
}
