package com.jobpilot.user.domain;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * PUT 整体替换语义测试（E.2-B1 Q-C 已裁决）。
 *
 * <p><b>本类只回答一个问题</b>：请求里"没写"、"写了 null"、"写了空串"、"真的清空"
 * 四种情况分别会得到什么结果？答案必须是：<b>四者一致，都清空</b>，
 * 且清空之后还能重新填值（否则"清空"就是单向不可逆的破坏）。
 *
 * <p>之所以要单开一个测试类：E.2-B 的原实现是「{@code null} = 不修改」，那个语义
 * 让字段<b>永远无法清空</b>。这是一个静默的功能缺陷（不报错、不丢数据，只是永远清不掉），
 * 必须有独立的、按输入形态穷举的测试守着，否则很容易在后续重构中被"优化"回去。
 */
class UserProfileReplaceTest {

    private static final Instant NOW = Instant.parse("2026-11-27T06:00:00Z");

    private static final long ID = 10L;

    private static final long USER_ID = 7L;

    /** 满值样本：五个内容字段都有值。 */
    private static UserProfile full() {
        return new UserProfile(
                ID, USER_ID, "后端工程师", "十年经验", "重庆",
                List.of("Backend", "Platform"), List.of("remote"), NOW);
    }

    // ------------------------------------------------------------------
    // 一、四种"清空"输入的等价性
    // ------------------------------------------------------------------

    @Test
    @DisplayName("显式 null ⇒ 清空该字段（不是\"不修改\"）")
    void explicitNull_clearsField() {
        UserProfile replaced = full().replace(null, "十年经验", "重庆", null, null);

        assertThat(replaced.headline()).isNull();
        assertThat(replaced.summary()).isEqualTo("十年经验");
        assertThat(replaced.location()).isEqualTo("重庆");
        assertThat(replaced.targetRoles()).isNull();
        assertThat(replaced.workplacePrefs()).isNull();
    }

    @Test
    @DisplayName("空字符串 ⇒ 清空（与 null 等价）")
    void emptyString_clearsField() {
        UserProfile replaced = full().replace("", "", "", null, null);

        assertThat(replaced.headline()).isNull();
        assertThat(replaced.summary()).isNull();
        assertThat(replaced.location()).isNull();
    }

    @Test
    @DisplayName("全空白字符串 ⇒ 清空（\"   \" 不是合法内容）")
    void blankString_clearsField() {
        UserProfile replaced = full().replace("   ", "\t\n ", "  ", null, null);

        assertThat(replaced.headline()).isNull();
        assertThat(replaced.summary()).isNull();
        assertThat(replaced.location()).isNull();
    }

    @Test
    @DisplayName("空数组 ⇒ 清空（与 null 归一，库里不出现 '[]' 与 NULL 两种空）")
    void emptyList_clearsField() {
        UserProfile replaced = full().replace("h", "s", "l", List.of(), List.of());

        assertThat(replaced.targetRoles()).isNull();
        assertThat(replaced.workplacePrefs()).isNull();
    }

    // ------------------------------------------------------------------
    // 二、"能清空"这件事本身（原实现做不到）
    // ------------------------------------------------------------------

    @Test
    @DisplayName("全部字段可被清空：结果全为 null，且 id/userId/createdAt 不受影响")
    void allFieldsCanBeCleared() {
        UserProfile replaced = full().replace(null, null, null, null, null);

        assertThat(replaced.headline()).isNull();
        assertThat(replaced.summary()).isNull();
        assertThat(replaced.location()).isNull();
        assertThat(replaced.targetRoles()).isNull();
        assertThat(replaced.workplacePrefs()).isNull();

        assertThat(replaced.id()).isEqualTo(ID);
        assertThat(replaced.userId()).isEqualTo(USER_ID);
        assertThat(replaced.createdAt()).isEqualTo(NOW);
    }

    @Test
    @DisplayName("清空后可重新填值（是可逆操作，不是单向破坏）")
    void clearedFieldsCanBeRefilled() {
        UserProfile cleared = full().replace(null, null, null, null, null);
        UserProfile refilled = cleared.replace("架构师", "新描述", "成都", List.of("Arch"), List.of("hybrid"));

        assertThat(refilled.headline()).isEqualTo("架构师");
        assertThat(refilled.summary()).isEqualTo("新描述");
        assertThat(refilled.location()).isEqualTo("成都");
        assertThat(refilled.targetRoles()).containsExactly("Arch");
        assertThat(refilled.workplacePrefs()).containsExactly("hybrid");
    }

    // ------------------------------------------------------------------
    // 三、正常替换
    // ------------------------------------------------------------------

    @Test
    @DisplayName("非空值：trim 后存储（前后空格不入库）")
    void nonBlankValues_areTrimmed() {
        UserProfile replaced = full().replace("  架构师  ", "  描述  ", "  成都  ", null, null);

        assertThat(replaced.headline()).isEqualTo("架构师");
        assertThat(replaced.summary()).isEqualTo("描述");
        assertThat(replaced.location()).isEqualTo("成都");
    }

    @Test
    @DisplayName("长度边界：恰好 200/128 通过，超出 1 字符被拒")
    void lengthBoundary() {
        UserProfile ok = full().replace("h".repeat(200), null, "l".repeat(128), null, null);
        assertThat(ok.headline()).hasSize(200);
        assertThat(ok.location()).hasSize(128);

        assertThatThrownBy(() -> full().replace("h".repeat(201), null, null, null, null))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("200");

        assertThatThrownBy(() -> full().replace(null, null, "l".repeat(129), null, null))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("128");
    }

    @Test
    @DisplayName("列表含空白元素：拒绝而非静默丢弃（丢元素会让\"提交 5 存 3\"不可见）")
    void blankListElement_isRejected() {
        assertThatThrownBy(() -> full().replace(null, null, null, List.of("ok", "  "), null))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("空白元素");
    }

    // ------------------------------------------------------------------
    // 四、不可变性与防御性拷贝
    // ------------------------------------------------------------------

    @Test
    @DisplayName("replace 返回新实例：原对象完全不变")
    void replace_doesNotMutateOriginal() {
        UserProfile original = full();
        original.replace("架构师", null, null, List.of("Arch"), null);

        assertThat(original.headline()).isEqualTo("后端工程师");
        assertThat(original.summary()).isEqualTo("十年经验");
        assertThat(original.targetRoles()).containsExactly("Backend", "Platform");
    }

    @Test
    @DisplayName("替换后的列表做防御性拷贝：外部修改不渗透进领域对象")
    void replacedList_isDefensivelyCopied() {
        List<String> mutable = new ArrayList<>();
        mutable.add("Arch");

        UserProfile replaced = full().replace(null, null, null, mutable, null);
        mutable.add("Injected");

        assertThat(replaced.targetRoles()).containsExactly("Arch");
    }

    @Test
    @DisplayName("id / userId / createdAt 不可被替换（replace 无此参数，只能继承）")
    void identityFieldsAreNotReplaceable() {
        UserProfile replaced = full().replace("任意", "任意", "任意", List.of("x"), List.of("y"));

        assertThat(replaced.id()).isEqualTo(ID);
        assertThat(replaced.userId()).isEqualTo(USER_ID);
        assertThat(replaced.createdAt()).isEqualTo(NOW);
    }
}
