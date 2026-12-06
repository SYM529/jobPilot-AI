package com.jobpilot.resume.extract;

import static org.assertj.core.api.Assertions.assertThat;

import java.math.BigDecimal;
import java.util.List;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import com.jobpilot.claim.domain.ClaimType;

/**
 * 独立校验层测试（E.5-C）。
 *
 * <p>覆盖：正常候选、多候选、证据逐字一致、偏移错误、证据不存在、越界、
 * 页码/段落校验、置信度、未知类别、批次去重、无证据候选不入库。
 */
class FactCandidateValidatorTest {

    private static final String RESUME = "专业技能：\n熟悉 Java 与 Spring Boot\n工作经历：\n6 年后端开发经验\n";

    private static final String SKILL_LINE = "熟悉 Java 与 Spring Boot";

    private static int skillStart() {
        return RESUME.indexOf(SKILL_LINE);
    }

    /** 合法候选（evidenceText 逐字一致、段落序号按 1-based 给出；null = 无法确定段落）。 */
    private static ResumeFactExtractor.FactCandidate candidate(
            String category, String evidence, int start, Integer paragraph) {
        return new ResumeFactExtractor.FactCandidate(
                category, evidence, evidence, start, start + evidence.length(),
                paragraph, null, null);
    }

    @Test
    @DisplayName("正常候选：通过全部规则并解析出类别")
    void validCandidatePasses() {
        FactCandidateValidator.Report report = FactCandidateValidator.validate(
                List.of(candidate("skill", SKILL_LINE, skillStart(), 2)), RESUME);

        assertThat(report.totalCount()).isEqualTo(1);
        assertThat(report.valid()).hasSize(1);
        assertThat(report.valid().get(0).claimType()).isEqualTo(ClaimType.SKILL);
        assertThat(report.rejected()).isEmpty();
        assertThat(report.duplicatesInBatch()).isZero();
    }

    @Test
    @DisplayName("多个候选：全部通过且互不影响")
    void multipleCandidatesPass() {
        int startB = RESUME.indexOf("6 年后端开发经验");
        FactCandidateValidator.Report report = FactCandidateValidator.validate(
                List.of(
                        candidate("skill", SKILL_LINE, skillStart(), 2),
                        candidate("experience", "6 年后端开发经验", startB, 4)),
                RESUME);

        assertThat(report.valid()).hasSize(2);
        assertThat(report.rejected()).isEmpty();
    }

    @Test
    @DisplayName("偏移长度与证据不一致：拒绝")
    void offsetLengthMismatchRejected() {
        ResumeFactExtractor.FactCandidate bad = new ResumeFactExtractor.FactCandidate(
                "skill", SKILL_LINE, SKILL_LINE, skillStart(), skillStart() + 10,
                1, null, null);
        FactCandidateValidator.Report report =
                FactCandidateValidator.validate(List.of(bad), RESUME);

        assertThat(report.valid()).isEmpty();
        assertThat(report.rejected()).hasSize(1);
        assertThat(report.rejected().get(0).reason()).isEqualTo("offset_length_mismatch");
    }

    @Test
    @DisplayName("证据不存在于原文（模型改写）：拒绝")
    void fabricatedEvidenceRejected() {
        String fabricated = "精通 Java 架构设计";
        ResumeFactExtractor.FactCandidate bad = new ResumeFactExtractor.FactCandidate(
                "skill", fabricated, fabricated, skillStart(), skillStart() + fabricated.length(),
                1, null, null);
        FactCandidateValidator.Report report =
                FactCandidateValidator.validate(List.of(bad), RESUME);

        assertThat(report.valid()).isEmpty();
        assertThat(report.rejected().get(0).reason()).isEqualTo("evidence_not_verbatim");
    }

    @Test
    @DisplayName("越界偏移：拒绝")
    void outOfRangeOffsetRejected() {
        ResumeFactExtractor.FactCandidate bad = new ResumeFactExtractor.FactCandidate(
                "skill", "任意文本", "任意文本", RESUME.length() - 2, RESUME.length() + 5,
                0, null, null);
        FactCandidateValidator.Report report =
                FactCandidateValidator.validate(List.of(bad), RESUME);

        assertThat(report.valid()).isEmpty();
        assertThat(report.rejected().get(0).reason()).isEqualTo("offset_out_of_range");
    }

    @Test
    @DisplayName("负偏移与空区间：拒绝")
    void negativeAndEmptyOffsetsRejected() {
        ResumeFactExtractor.FactCandidate negative = new ResumeFactExtractor.FactCandidate(
                "skill", "文本", "文本", -1, 3, 0, null, null);
        ResumeFactExtractor.FactCandidate empty = new ResumeFactExtractor.FactCandidate(
                "skill", "空区间", "空区间", 5, 5, 0, null, null);
        FactCandidateValidator.Report report =
                FactCandidateValidator.validate(List.of(negative, empty), RESUME);

        assertThat(report.valid()).isEmpty();
        assertThat(report.rejected()).hasSize(2);
    }

    @Test
    @DisplayName("段落序号与偏移所在行不一致：拒绝（历史 0-based 偏移量不得再被接受）")
    void paragraphMismatchRejected() {
        // E.9-R1：SKILL_LINE 在第 2 行，正确段落是 2；给 0-based 时代的 1 必须被拒
        FactCandidateValidator.Report report = FactCandidateValidator.validate(
                List.of(candidate("skill", SKILL_LINE, skillStart(), 1)), RESUME);

        assertThat(report.valid()).isEmpty();
        assertThat(report.rejected().get(0).reason()).isEqualTo("paragraph_mismatch");
    }

    @Test
    @DisplayName("1-based：第一行的事实段落序号为 1")
    void firstParagraphIsOne() {
        String text = "熟悉 Java\n熟悉 Redis\n";
        FactCandidateValidator.Report report = FactCandidateValidator.validate(
                List.of(candidate("skill", "熟悉 Java", 0, 1)), text);

        assertThat(report.valid()).hasSize(1);
        assertThat(report.rejected()).isEmpty();
    }

    @Test
    @DisplayName("1-based：第二行的事实段落序号为 2，给 1 被拒")
    void secondParagraphIsTwo() {
        String text = "熟悉 Java\n熟悉 Redis\n";
        int start = text.indexOf("熟悉 Redis");

        assertThat(FactCandidateValidator.validate(
                List.of(candidate("skill", "熟悉 Redis", start, 2)), text).valid()).hasSize(1);
        assertThat(FactCandidateValidator.validate(
                List.of(candidate("skill", "熟悉 Redis", start, 1)), text)
                .rejected().get(0).reason()).isEqualTo("paragraph_mismatch");
    }

    @Test
    @DisplayName("paragraph=0 被拒（1-based：第 0 段不存在）")
    void zeroParagraphRejected() {
        String text = "熟悉 Java\n";
        FactCandidateValidator.Report report = FactCandidateValidator.validate(
                List.of(candidate("skill", "熟悉 Java", 0, 0)), text);

        assertThat(report.valid()).isEmpty();
        assertThat(report.rejected().get(0).reason()).isEqualTo("paragraph_mismatch");
    }

    @Test
    @DisplayName("paragraph=null 通过（E.9-R2：无法确定段落，跳过一致性判定）")
    void nullParagraphAccepted() {
        FactCandidateValidator.Report report = FactCandidateValidator.validate(
                List.of(candidate("skill", SKILL_LINE, skillStart(), null)), RESUME);

        assertThat(report.valid()).hasSize(1);
        assertThat(report.rejected()).isEmpty();
        assertThat(report.valid().get(0).candidate().paragraph()).isNull();
    }

    @Test
    @DisplayName("页码校验：出现非法页码拒绝；null 通过（纯文本无页边界）")
    void pageValidation() {
        ResumeFactExtractor.FactCandidate badPage = new ResumeFactExtractor.FactCandidate(
                "skill", SKILL_LINE, SKILL_LINE, skillStart(), skillStart() + SKILL_LINE.length(),
                2, 0, null);
        FactCandidateValidator.Report bad =
                FactCandidateValidator.validate(List.of(badPage), RESUME);
        assertThat(bad.rejected().get(0).reason()).isEqualTo("invalid_page");

        FactCandidateValidator.Report good = FactCandidateValidator.validate(
                List.of(candidate("skill", SKILL_LINE, skillStart(), 2)), RESUME);
        assertThat(good.valid()).hasSize(1);
    }

    @Test
    @DisplayName("置信度超出 [0,1]：拒绝；null（规则抽取器不提供）通过")
    void confidenceValidation() {
        ResumeFactExtractor.FactCandidate bad = new ResumeFactExtractor.FactCandidate(
                "skill", SKILL_LINE, SKILL_LINE, skillStart(), skillStart() + SKILL_LINE.length(),
                2, null, new BigDecimal("1.5"));
        FactCandidateValidator.Report report =
                FactCandidateValidator.validate(List.of(bad), RESUME);
        assertThat(report.rejected().get(0).reason()).isEqualTo("invalid_confidence");
    }

    @Test
    @DisplayName("未知类别：拒绝")
    void unknownCategoryRejected() {
        ResumeFactExtractor.FactCandidate bad = new ResumeFactExtractor.FactCandidate(
                "hobby", "喜欢摄影", "喜欢摄影", 0, 4, 0, null, null);
        FactCandidateValidator.Report report =
                FactCandidateValidator.validate(List.of(bad), RESUME);
        assertThat(report.rejected().get(0).reason()).isEqualTo("unknown_category");
    }

    @Test
    @DisplayName("批次去重：同类别同文本重复候选计数，不入 valid")
    void duplicatesInBatchCounted() {
        FactCandidateValidator.Report report = FactCandidateValidator.validate(
                List.of(
                        candidate("skill", SKILL_LINE, skillStart(), 2),
                        candidate("skill", SKILL_LINE, skillStart(), 2)),
                RESUME);

        assertThat(report.valid()).hasSize(1);
        assertThat(report.duplicatesInBatch()).isEqualTo(1);
    }

    @Test
    @DisplayName("无证据候选（全部被拒）：valid 为空，绝无入库通道")
    void noValidCandidateMeansNothingToInsert() {
        ResumeFactExtractor.FactCandidate bad = new ResumeFactExtractor.FactCandidate(
                "skill", "编造的证据", "编造的证据", 0, 5, 0, null, null);
        FactCandidateValidator.Report report =
                FactCandidateValidator.validate(List.of(bad), RESUME);

        assertThat(report.valid()).isEmpty();
        assertThat(report.rejected()).hasSize(1);
    }
}
