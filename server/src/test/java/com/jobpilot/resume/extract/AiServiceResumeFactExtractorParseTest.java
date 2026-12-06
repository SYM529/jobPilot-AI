package com.jobpilot.resume.extract;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Clock;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.web.client.RestClient;

import com.jobpilot.match.parse.InternalCallSigner;
import com.jobpilot.resume.config.AiServiceProperties;

/**
 * AI→Spring 边界的<b>键存在性</b>契约测试（E.9-R1-R2-AI-BOUNDARY-FIX）。
 *
 * <p><b>为什么必须测 parse() 本身</b>：record 反序列化对"缺键"和"显式 null"都得到
 * {@code null}，两者只在这一段代码里可区分。只测一个旁路 helper 无法证明真实入口
 * 的行为，所以下面的用例全部走 {@link AiServiceResumeFactExtractor#parse(String)}。
 *
 * <p>契约（与 AI 侧 camelCase 输出一致；{@code startOffset}/{@code endOffset} 即落库的
 * {@code char_start}/{@code char_end}）：
 * <ul>
 *   <li>{@code category / factText / evidenceText}：键必须存在且非空白；</li>
 *   <li>{@code startOffset / endOffset}：键必须存在、必须是整数，<b>显式 null 拒绝</b>；</li>
 *   <li>{@code paragraph}：键必须存在，值可为 null（1-based，0 与负数拒绝）；</li>
 *   <li>{@code page}：键必须存在，值可为 null（Q-25）；</li>
 *   <li>{@code confidence}：AI 契约不提供，<b>不要求存在</b>，存在时可为 null。</li>
 * </ul>
 */
class AiServiceResumeFactExtractorParseTest {

    private static final AiServiceResumeFactExtractor EXTRACTOR = new AiServiceResumeFactExtractor(
            new AiServiceProperties(),
            RestClient.create(),
            new InternalCallSigner("test-secret", Clock.systemUTC()));

    /** 完全合规的候选（paragraph = 2，1-based；page = null）。 */
    private static final String CANDIDATE_OK = """
            {"category":"skill","factText":"熟悉 Java","evidenceText":"熟悉 Java",\
            "startOffset":6,"endOffset":13,"paragraph":2,"page":null}""";

    private static String response(String... candidates) {
        return """
                {"extractorVersion":"rules-resume-2","modelStatus":"NOT_CONFIGURED",\
                "realModel":false,"candidates":[%s],"unlocatable":[]}"""
                .formatted(String.join(",", candidates));
    }

    private static ResumeFactExtractor.ExtractionOutcome parse(String body) {
        return EXTRACTOR.parse(body);
    }

    private static void assertRejected(ResumeFactExtractor.ExtractionOutcome outcome) {
        assertThat(outcome.failureReason()).isEqualTo("ai_invalid_response");
        assertThat(outcome.candidates())
                .as("失败时不得返回任何候选（不存在部分成功）")
                .isEmpty();
    }

    // ------------------------------------------------------------------
    // A / B：合法值域（null 与 1-based 都接受）
    // ------------------------------------------------------------------

    @Test
    @DisplayName("A 四键齐备 + paragraph=null → 接受，段落保持 null（不折算成 0/1）")
    void nullParagraphAccepted() {
        String body = response("""
                {"category":"skill","factText":"熟悉 Java","evidenceText":"熟悉 Java",\
                "startOffset":6,"endOffset":13,"paragraph":null,"page":null}""");

        ResumeFactExtractor.ExtractionOutcome outcome = parse(body);

        assertThat(outcome.failureReason()).isNull();
        assertThat(outcome.candidates()).hasSize(1);
        assertThat(outcome.candidates().get(0).paragraph()).isNull();
        assertThat(outcome.candidates().get(0).page()).isNull();
    }

    @Test
    @DisplayName("B 四键齐备 + paragraph=1 → 接受，段落为 1（1-based 第一段）")
    void firstParagraphAccepted() {
        String body = response("""
                {"category":"skill","factText":"熟悉 Java","evidenceText":"熟悉 Java",\
                "startOffset":6,"endOffset":13,"paragraph":1,"page":1}""");

        ResumeFactExtractor.ExtractionOutcome outcome = parse(body);

        assertThat(outcome.failureReason()).isNull();
        assertThat(outcome.candidates()).hasSize(1);
        assertThat(outcome.candidates().get(0).paragraph()).isEqualTo(1);
        assertThat(outcome.candidates().get(0).page()).isEqualTo(1);
    }

    // ------------------------------------------------------------------
    // C–F：缺键一律拒绝（不得静默折算为 null）
    // ------------------------------------------------------------------

    @Test
    @DisplayName("C 缺 paragraph 键 → ai_invalid_response（缺键 ≠ 显式 null）")
    void missingParagraphKeyRejected() {
        assertRejected(parse(response("""
                {"category":"skill","factText":"熟悉 Java","evidenceText":"熟悉 Java",\
                "startOffset":6,"endOffset":13,"page":null}""")));
    }

    @Test
    @DisplayName("D 缺 page 键 → ai_invalid_response")
    void missingPageKeyRejected() {
        assertRejected(parse(response("""
                {"category":"skill","factText":"熟悉 Java","evidenceText":"熟悉 Java",\
                "startOffset":6,"endOffset":13,"paragraph":2}""")));
    }

    @Test
    @DisplayName("E 缺 startOffset（char_start）键 → ai_invalid_response")
    void missingCharStartKeyRejected() {
        assertRejected(parse(response("""
                {"category":"skill","factText":"熟悉 Java","evidenceText":"熟悉 Java",\
                "endOffset":13,"paragraph":2,"page":null}""")));
    }

    @Test
    @DisplayName("F 缺 endOffset（char_end）键 → ai_invalid_response")
    void missingCharEndKeyRejected() {
        assertRejected(parse(response("""
                {"category":"skill","factText":"熟悉 Java","evidenceText":"熟悉 Java",\
                "startOffset":6,"paragraph":2,"page":null}""")));
    }

    @Test
    @DisplayName("缺 category / factText / evidenceText 键 → ai_invalid_response")
    void missingTextKeysRejected() {
        assertRejected(parse(response("""
                {"factText":"熟悉 Java","evidenceText":"熟悉 Java",\
                "startOffset":6,"endOffset":13,"paragraph":2,"page":null}""")));
        assertRejected(parse(response("""
                {"category":"skill","evidenceText":"熟悉 Java",\
                "startOffset":6,"endOffset":13,"paragraph":2,"page":null}""")));
        assertRejected(parse(response("""
                {"category":"skill","factText":"熟悉 Java",\
                "startOffset":6,"endOffset":13,"paragraph":2,"page":null}""")));
    }

    // ------------------------------------------------------------------
    // G / H：字符锚点显式 null 拒绝（null 偏移无法定位，不能当 0 用）
    // ------------------------------------------------------------------

    @Test
    @DisplayName("G startOffset=null → ai_invalid_response")
    void nullCharStartRejected() {
        assertRejected(parse(response("""
                {"category":"skill","factText":"熟悉 Java","evidenceText":"熟悉 Java",\
                "startOffset":null,"endOffset":13,"paragraph":2,"page":null}""")));
    }

    @Test
    @DisplayName("H endOffset=null → ai_invalid_response")
    void nullCharEndRejected() {
        assertRejected(parse(response("""
                {"category":"skill","factText":"熟悉 Java","evidenceText":"熟悉 Java",\
                "startOffset":6,"endOffset":null,"paragraph":2,"page":null}""")));
    }

    // ------------------------------------------------------------------
    // I / J：1-based 既有规则（0 与负数拒绝）
    // ------------------------------------------------------------------

    @Test
    @DisplayName("I paragraph=0 → ai_invalid_response（1-based：第 0 段不存在）")
    void zeroParagraphRejected() {
        assertRejected(parse(response("""
                {"category":"skill","factText":"熟悉 Java","evidenceText":"熟悉 Java",\
                "startOffset":6,"endOffset":13,"paragraph":0,"page":null}""")));
    }

    @Test
    @DisplayName("J paragraph=-1 → ai_invalid_response")
    void negativeParagraphRejected() {
        assertRejected(parse(response("""
                {"category":"skill","factText":"熟悉 Java","evidenceText":"熟悉 Java",\
                "startOffset":6,"endOffset":13,"paragraph":-1,"page":null}""")));
    }

    // ------------------------------------------------------------------
    // K / L：confidence 不受本次预检影响
    // ------------------------------------------------------------------

    @Test
    @DisplayName("K confidence 缺省（AI 契约不提供）→ 仍接受，confidence 为 null")
    void absentConfidenceStillAccepted() {
        ResumeFactExtractor.ExtractionOutcome outcome = parse(response(CANDIDATE_OK));

        assertThat(outcome.failureReason()).isNull();
        assertThat(outcome.candidates()).hasSize(1);
        assertThat(outcome.candidates().get(0).confidence()).isNull();
    }

    @Test
    @DisplayName("L 显式 confidence=null → 接受，语义不变")
    void explicitNullConfidenceAccepted() {
        String body = response("""
                {"category":"skill","factText":"熟悉 Java","evidenceText":"熟悉 Java",\
                "startOffset":6,"endOffset":13,"paragraph":2,"page":null,"confidence":null}""");

        ResumeFactExtractor.ExtractionOutcome outcome = parse(body);

        assertThat(outcome.failureReason()).isNull();
        assertThat(outcome.candidates()).hasSize(1);
        assertThat(outcome.candidates().get(0).confidence()).isNull();
    }

    // ------------------------------------------------------------------
    // M / N：整批原子性 与 既有未知字段行为
    // ------------------------------------------------------------------

    @Test
    @DisplayName("M 第二项缺 paragraph → 整批拒绝，第一项也不得返回（无部分成功）")
    void batchRejectedWhenAnyCandidateMissingKey() {
        String body = response(
                CANDIDATE_OK,
                """
                        {"category":"skill","factText":"熟悉 Redis","evidenceText":"熟悉 Redis",\
                        "startOffset":20,"endOffset":26,"page":null}""");

        ResumeFactExtractor.ExtractionOutcome outcome = parse(body);

        assertRejected(outcome);
    }

    @Test
    @DisplayName("N 未知字段 → 维持 FAIL_ON_UNKNOWN_PROPERTIES 行为（ai_invalid_response）")
    void unknownFieldStillRejected() {
        assertRejected(parse(response("""
                {"category":"skill","factText":"熟悉 Java","evidenceText":"熟悉 Java",\
                "startOffset":6,"endOffset":13,"paragraph":2,"page":null,"modelGuess":"高"}""")));
    }

    @Test
    @DisplayName("既有行为不回退：candidates 缺失 / 空数组 / 非 JSON → 均 ai_invalid_response")
    void existingStructuralFailuresUnchanged() {
        assertRejected(parse("""
                {"extractorVersion":"rules-resume-2","modelStatus":"NOT_CONFIGURED",\
                "realModel":false,"unlocatable":[]}"""));
        assertRejected(parse("not-a-json"));
        assertRejected(parse("   "));

        ResumeFactExtractor.ExtractionOutcome empty = parse(response());
        assertThat(empty.failureReason()).isNull();
        assertThat(empty.candidates()).isEmpty();
    }
}
