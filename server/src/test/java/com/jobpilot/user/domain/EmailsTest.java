package com.jobpilot.user.domain;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

/**
 * 邮箱规范化（E.2-C2-b；Q-04 的工程处置 = 应用层统一归一）。
 */
class EmailsTest {

    @ParameterizedTest
    @CsvSource({
            "  User@Example.COM  , user@example.com",
            "USER@EXAMPLE.COM, user@example.com",
            "a@B.c, a@b.c",
            "user+tag@Example.com, user+tag@example.com"
    })
    @DisplayName("规范化 = trim + 全小写")
    void normalize_trimsAndLowercases(String raw, String expected) {
        assertThat(Emails.normalize(raw)).isEqualTo(expected);
    }

    @Test
    @DisplayName("中文/Unicode 本地部分同样按 ROOT 区域小写")
    void normalize_unicodeUsesRootLocale() {
        assertThat(Emails.normalize("ÜSER@Example.COM")).isEqualTo("üser@example.com");
    }

    @Test
    @DisplayName("null / 空白拒绝")
    void normalize_rejectsNullOrBlank() {
        assertThatThrownBy(() -> Emails.normalize(null))
                .isInstanceOf(NullPointerException.class);
        assertThatThrownBy(() -> Emails.normalize("   "))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    @DisplayName("Q-04：同一邮箱的不同大小写/空白输入坍缩为同一规范化值（不可能绕过唯一性）")
    void normalize_variantsCollapseToSameValue() {
        String canonical = Emails.normalize("user@example.com");
        assertThat(Emails.normalize("USER@EXAMPLE.COM")).isEqualTo(canonical);
        assertThat(Emails.normalize("  User@Example.com ")).isEqualTo(canonical);
        assertThat(Emails.normalize("\tuser@example.com\n")).isEqualTo(canonical);
        assertThat(Emails.normalize("user@Example.Com")).isEqualTo(canonical);
        // 规范化幂等：normalize(normalize(x)) == normalize(x)
        assertThat(Emails.normalize(canonical)).isEqualTo(canonical);
    }
}
