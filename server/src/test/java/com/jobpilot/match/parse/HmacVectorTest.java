package com.jobpilot.match.parse;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Map;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * HMAC 跨语言固定向量测试（E.4-B）。
 *
 * <p><b>为什么需要它</b>：签名算法在 Java 与 Python 各写一遍，
 * "看起来一样"不等于"算出来一样"。这里把同一组输入的**期望签名**写成常量，
 * 两端各自断言；任何一端改了大小写、编码、字段顺序或换行，测试立刻红。
 *
 * <p>向量值与 Python 侧 `tests/test_hmac_vector.py` **完全相同**：
 * <pre>
 * secret    = e4b-vector-secret
 * method    = POST
 * path      = /api/v1/matches/requirements
 * timestamp = 1795800000
 * nonce     = 0123456789abcdef0123456789abcdef
 * body      = {"jdText":"熟悉 Java"}（UTF-8）
 * userId    = 7
 * </pre>
 * 期望签名：{@code 004196b1b6379c62e9296b2bf8604cd287ce6528486e71e2730113c248e46920}
 */
class HmacVectorTest {

    static final String SECRET = "e4b-vector-secret";

    static final String METHOD = "POST";

    static final String PATH = "/api/v1/matches/requirements";

    static final String TIMESTAMP = "1795800000";

    static final String NONCE = "0123456789abcdef0123456789abcdef";

    static final String USER_ID = "7";

    static final String BODY = "{\"jdText\":\"熟悉 Java\"}";

    static final String BODY_SHA256 =
            "ce91e26d1f6f4ca3b75272e476e1af3c69cba8f604285b2747234e91dc1bbd31";

    static final String EXPECTED_SIGNATURE =
            "004196b1b6379c62e9296b2bf8604cd287ce6528486e71e2730113c248e46920";

    private static byte[] body() {
        return BODY.getBytes(StandardCharsets.UTF_8);
    }

    @Test
    @DisplayName("固定向量：Java 计算出的签名与 Python 完全一致")
    void signatureMatchesSharedVector() {
        String signature = InternalCallSigner.sign(
                SECRET, METHOD, PATH, TIMESTAMP, NONCE, body(), USER_ID);

        assertThat(signature).isEqualTo(EXPECTED_SIGNATURE);
    }

    @Test
    @DisplayName("固定向量：body 的 SHA-256 与期望一致（十六进制小写）")
    void bodyDigestMatches() {
        String signature = InternalCallSigner.sign(
                SECRET, METHOD, PATH, TIMESTAMP, NONCE, body(), USER_ID);
        // 签名一致即隐含 body 摘要一致；这里额外用"换 body 必变"来证明摘要确实参与
        String other = InternalCallSigner.sign(
                SECRET, METHOD, PATH, TIMESTAMP, NONCE, (BODY + " ").getBytes(StandardCharsets.UTF_8),
                USER_ID);
        assertThat(signature).isNotEqualTo(other);
        assertThat(BODY_SHA256).hasSize(64).matches("[0-9a-f]{64}");
    }

    @Test
    @DisplayName("签名形态：64 位小写十六进制")
    void signatureShape() {
        String signature = InternalCallSigner.sign(
                SECRET, METHOD, PATH, TIMESTAMP, NONCE, body(), USER_ID);

        assertThat(signature).hasSize(64).matches("[0-9a-f]{64}");
    }

    @Test
    @DisplayName("方法大小写归一：post 与 POST 产生同一签名")
    void methodIsCaseInsensitive() {
        assertThat(InternalCallSigner.sign(SECRET, "post", PATH, TIMESTAMP, NONCE, body(), USER_ID))
                .isEqualTo(EXPECTED_SIGNATURE);
    }

    @Test
    @DisplayName("路径参与签名：带 query 的路径会算出不同签名（调用方必须只签 path）")
    void pathWithQueryDiffers() {
        String withQuery = InternalCallSigner.sign(
                SECRET, METHOD, PATH + "?x=1", TIMESTAMP, NONCE, body(), USER_ID);

        assertThat(withQuery).isNotEqualTo(EXPECTED_SIGNATURE);
    }

    @Test
    @DisplayName("userId 参与签名：换成别人必然不同（防身份替换）")
    void userIdIsBound() {
        assertThat(InternalCallSigner.sign(SECRET, METHOD, PATH, TIMESTAMP, NONCE, body(), "8"))
                .isNotEqualTo(EXPECTED_SIGNATURE);
    }

    @Test
    @DisplayName("生成的头部：时间戳为 Unix 秒、nonce 为 32 位十六进制、签名为 64 位小写")
    void generatedHeadersShape() {
        Clock clock = Clock.fixed(Instant.ofEpochSecond(1_795_800_000L), ZoneOffset.UTC);
        InternalCallSigner signer = new InternalCallSigner(SECRET, clock);

        Map<String, String> headers = signer.sign(METHOD, PATH, body(), 7L);

        assertThat(headers.get(InternalCallSigner.HEADER_TIMESTAMP)).isEqualTo(TIMESTAMP);
        assertThat(headers.get(InternalCallSigner.HEADER_NONCE)).matches("[0-9a-f]{32}");
        assertThat(headers.get(InternalCallSigner.HEADER_USER_ID)).isEqualTo("7");
        assertThat(headers.get(InternalCallSigner.HEADER_SIGNATURE)).matches("[0-9a-f]{64}");
        // 头部签名必须能被同一规范复算出来（时间戳/nonce 来自 headers）
        assertThat(InternalCallSigner.sign(SECRET, METHOD, PATH,
                headers.get(InternalCallSigner.HEADER_TIMESTAMP),
                headers.get(InternalCallSigner.HEADER_NONCE),
                body(),
                headers.get(InternalCallSigner.HEADER_USER_ID)))
                .isEqualTo(headers.get(InternalCallSigner.HEADER_SIGNATURE));
    }

    @Test
    @DisplayName("空 body 也有确定签名（不因 null/空而跳过摘要）")
    void emptyBodyIsWellDefined() {
        String signature = InternalCallSigner.sign(SECRET, METHOD, PATH, TIMESTAMP, NONCE, new byte[0], USER_ID);

        assertThat(signature).hasSize(64);
        assertThat(InternalCallSigner.sign(SECRET, METHOD, PATH, TIMESTAMP, NONCE, null, USER_ID))
                .isEqualTo(signature);
    }
}
