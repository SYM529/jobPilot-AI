package com.jobpilot.user.domain;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.ArrayList;
import java.util.List;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * {@link UserProfileDraft} 测试（E.2-D2，落实 E.2-D1 U-3/U-4/U-6/U-7）。
 *
 * <p>重点：字符上限的 Unicode 计数语义（提示词 §6.1）——
 * 按 '{@code String.length()}'（UTF-16 码元）计，中文（BMP）计 1、
 * 增补字符（emoji 等）计 2；该语义等于或严于 MySQL utf8mb4 的"字符"计数，
 * 且明确<b>不是</b> UTF-8 字节数。
 */
class UserProfileDraftTest {

    // ------------------------------------------------------------------
    // 归一（与 UserProfile 同源语义）
    // ------------------------------------------------------------------

    @Test
    @DisplayName("字符串归一：trim；空白串 → null")
    void stringNormalization() {
        UserProfileDraft draft = new UserProfileDraft("  标题  ", "  ", "  重庆  ", null, null);

        assertThat(draft.headline()).isEqualTo("标题");
        assertThat(draft.summary()).isNull();      // 全空白 → null（清空）
        assertThat(draft.location()).isEqualTo("重庆");
    }

    @Test
    @DisplayName("列表归一（U-6/U-7）：null、缺省、空数组统一 → null")
    void listNormalization() {
        assertThat(new UserProfileDraft(null, null, null, null, null).targetRoles()).isNull();
        assertThat(new UserProfileDraft(null, null, null, List.of(), List.of()).workplacePrefs())
                .isNull();
    }

    @Test
    @DisplayName("元素空白拒绝（不是静默丢弃）：null 与空白元素都拒绝")
    void listBlankElement_rejected() {
        assertThatThrownBy(() -> new UserProfileDraft(
                null, null, null, List.of("Backend", "  "), null))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("targetRoles");
        // List.of 不接受 null 元素，故用可变列表构造含 null 的输入
        List<String> withNull = new ArrayList<>();
        withNull.add("Backend");
        withNull.add(null);
        assertThatThrownBy(() -> new UserProfileDraft(
                null, null, null, withNull, null))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("targetRoles");
    }

    // ------------------------------------------------------------------
    // U-3：summary ≤ 2000 字符（Unicode 计数）
    // ------------------------------------------------------------------

    @Test
    @DisplayName("U-3 边界：恰好 2000 个中文字符（BMP，1 码元/字）通过")
    void summary_2000ChineseChars_passes() {
        assertThat(new UserProfileDraft(null, "中".repeat(2000), null, null, null).summary())
                .hasSize(2000);
    }

    @Test
    @DisplayName("U-3 边界：2001 个中文字符拒绝")
    void summary_2001ChineseChars_rejected() {
        assertThatThrownBy(() -> new UserProfileDraft(null, "中".repeat(2001), null, null, null))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("2000");
    }

    @Test
    @DisplayName("U-3 边界：恰好 2000 个 ASCII 字符通过")
    void summary_2000AsciiChars_passes() {
        assertThat(new UserProfileDraft(null, "a".repeat(2000), null, null, null).summary())
                .hasSize(2000);
    }

    @Test
    @DisplayName("U-3 边界：1000 个 emoji（增补字符，UTF-16 计 2）= 2000 码元，通过")
    void summary_1000SupplementaryChars_passes() {
        // 😀 是 U+1F600，UTF-16 为代理对（2 码元）：1000 个 emoji 恰好 2000 码元
        String emoji = "\uD83D\uDE00".repeat(1000);
        assertThat(new UserProfileDraft(null, emoji, null, null, null).summary()).hasSize(2000);
    }

    @Test
    @DisplayName("U-3 边界：1001 个 emoji = 2002 码元，拒绝（Java 计数严于 MySQL 字符语义）")
    void summary_1001SupplementaryChars_rejected() {
        String emoji = "\uD83D\uDE00".repeat(1001);
        assertThatThrownBy(() -> new UserProfileDraft(null, emoji, null, null, null))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("2000");
    }

    @Test
    @DisplayName("U-3 语义声明：不是 UTF-8 字节数——2000 个中文（UTF-8 6000 字节）通过")
    void summary_limitIsChars_notBytes() {
        // 若按 UTF-8 字节错误实现，"中"×2000（6000 字节）会被拒；正确语义应通过
        assertThat(new UserProfileDraft(null, "中".repeat(2000), null, null, null).summary())
                .isNotNull();
    }

    @Test
    @DisplayName("U-3 trim 后计数：超限发生在 trim 之后的长度上")
    void summary_capAppliesAfterTrim() {
        // 1999 个字符 + 2 个空白：trim 后 1999 ≤ 2000 → 通过
        assertThat(new UserProfileDraft(null, "中".repeat(1999) + "  ", null, null, null).summary())
                .hasSize(1999);
    }

    // ------------------------------------------------------------------
    // U-4：数组 ≤ 20 项 × 100 字符
    // ------------------------------------------------------------------

    @Test
    @DisplayName("U-4 边界：恰好 20 项、每项 100 字符 → 通过")
    void list_20ItemsOf100Chars_passes() {
        List<String> items = java.util.stream.IntStream.rangeClosed(1, 20)
                .mapToObj(i -> "长".repeat(100)).toList();
        UserProfileDraft draft = new UserProfileDraft(null, null, null, items, null);
        assertThat(draft.targetRoles()).hasSize(20);
    }

    @Test
    @DisplayName("U-4 边界：第 21 项拒绝")
    void list_21Items_rejected() {
        List<String> items = java.util.stream.IntStream.rangeClosed(1, 21)
                .mapToObj(i -> "r" + i).toList();

        assertThatThrownBy(() -> new UserProfileDraft(null, null, null, items, null))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("20");
    }

    @Test
    @DisplayName("U-4 边界：101 字符的元素拒绝；100 字符通过")
    void listElement_101Chars_rejected_100Chars_passes() {
        assertThatThrownBy(() -> new UserProfileDraft(
                null, null, null, List.of("长".repeat(101)), null))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("100");

        assertThat(new UserProfileDraft(
                null, null, null, List.of("长".repeat(100)), null).targetRoles())
                .hasSize(1);
    }

    @Test
    @DisplayName("U-4：元素的增补字符按 UTF-16 码元计（50 个 emoji = 100 码元，通过）")
    void listElement_supplementaryCharsCountedAsTwoUnits() {
        String emoji50 = "\uD83D\uDE00".repeat(50); // 100 码元
        assertThat(new UserProfileDraft(null, null, null, List.of(emoji50), null).targetRoles())
                .hasSize(1);

        String emoji51 = "\uD83D\uDE00".repeat(51); // 102 码元
        assertThatThrownBy(() -> new UserProfileDraft(null, null, null, List.of(emoji51), null))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("100");
    }

    @Test
    @DisplayName("归一结果不可变：外部修改原列表不影响 draft")
    void draft_isImmutable() {
        List<String> mutable = new ArrayList<>(List.of("Backend"));
        UserProfileDraft draft = new UserProfileDraft(null, null, null, mutable, null);
        mutable.add("Hacked");

        assertThat(draft.targetRoles()).containsExactly("Backend");
    }
}
