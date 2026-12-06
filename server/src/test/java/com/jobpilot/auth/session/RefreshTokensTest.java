package com.jobpilot.auth.session;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.HashSet;
import java.util.Set;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * refresh token 生成与摘要（E.2-C2-b；ADR-002 §2 的形态与熵要求）。
 */
class RefreshTokensTest {

    @Test
    @DisplayName("生成令牌：43 字符 base64url（32 字节 CSPRNG）")
    void generate_produces43CharBase64Url() {
        String token = RefreshTokens.generate();
        assertThat(token).hasSize(RefreshTokens.TOKEN_LENGTH);
        // base64url 字符集：不含 + / =，只有 URL 安全字符
        assertThat(token).matches("^[A-Za-z0-9_-]+$");
    }

    @Test
    @DisplayName("每次生成的令牌都不同（CSPRNG，禁止可预测）")
    void generate_isNotPredictable() {
        Set<String> seen = new HashSet<>();
        for (int i = 0; i < 1000; i++) {
            seen.add(RefreshTokens.generate());
        }
        assertThat(seen).hasSize(1000);
    }

    @Test
    @DisplayName("摘要：64 字符小写 hex，且不等于明文、不泄露明文")
    void sha256Hex_produces64CharLowercaseHex() {
        String token = RefreshTokens.generate();
        String hash = RefreshTokens.sha256Hex(token);
        assertThat(hash).hasSize(RefreshTokens.HASH_LENGTH);
        assertThat(hash).matches("^[0-9a-f]+$");
        assertThat(hash).isNotEqualTo(token);
    }

    @Test
    @DisplayName("摘要确定性：同一令牌两次摘要一致；不同令牌摘要不同")
    void sha256Hex_isDeterministicAndDistinct() {
        String a = RefreshTokens.generate();
        String b = RefreshTokens.generate();
        assertThat(RefreshTokens.sha256Hex(a)).isEqualTo(RefreshTokens.sha256Hex(a));
        assertThat(RefreshTokens.sha256Hex(a)).isNotEqualTo(RefreshTokens.sha256Hex(b));
    }

    @Test
    @DisplayName("null 令牌拒绝生成摘要")
    void sha256Hex_rejectsNull() {
        assertThatThrownBy(() -> RefreshTokens.sha256Hex(null))
                .isInstanceOf(NullPointerException.class);
    }
}
