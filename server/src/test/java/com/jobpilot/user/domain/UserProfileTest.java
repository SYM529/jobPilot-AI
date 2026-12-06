package com.jobpilot.user.domain;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * {@link UserProfile} 领域校验与部分更新语义测试（E.2-B2 / E.2-B7）。
 */
class UserProfileTest {

    private static final Instant NOW = Instant.parse("2026-11-26T14:00:00Z");

    private UserProfile sample() {
        return new UserProfile(
                10L, 7L, "后端工程师", "十年经验", "重庆",
                List.of("Backend"), List.of("remote"), NOW);
    }

    @Test
    @DisplayName("合法输入：字段按原样保留")
    void validProfile_keepsFields() {
        UserProfile profile = sample();

        assertThat(profile.userId()).isEqualTo(7L);
        assertThat(profile.headline()).isEqualTo("后端工程师");
        assertThat(profile.targetRoles()).containsExactly("Backend");
    }

    @Test
    @DisplayName("userId 必须为正：0 拒绝（隔离键不可缺失）")
    void userId_mustBePositive() {
        assertThatThrownBy(() -> new UserProfile(1L, 0L, null, null, null, null, null, NOW))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("userId");
    }

    @Test
    @DisplayName("id 必须为正：0 拒绝")
    void id_mustBePositive() {
        assertThatThrownBy(() -> new UserProfile(0L, 7L, null, null, null, null, null, NOW))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    @DisplayName("headline 超长（>200）：拒绝（候选长度 200）")
    void headline_tooLong_isRejected() {
        assertThatThrownBy(() -> new UserProfile(
                1L, 7L, "h".repeat(201), null, null, null, null, NOW))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("200");
    }

    @Test
    @DisplayName("location 超长（>128）：拒绝（候选长度 128）")
    void location_tooLong_isRejected() {
        assertThatThrownBy(() -> new UserProfile(
                1L, 7L, null, null, "l".repeat(129), null, null, NOW))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("128");
    }

    @Test
    @DisplayName("空白 headline/location 归一为 null（可空列）")
    void blankOptionalFields_becomeNull() {
        UserProfile profile = new UserProfile(1L, 7L, "   ", "  ", "  ", null, null, NOW);

        assertThat(profile.headline()).isNull();
        assertThat(profile.summary()).isNull();
        assertThat(profile.location()).isNull();
    }

    @Test
    @DisplayName("列表含空白元素：拒绝")
    void listWithBlankElement_isRejected() {
        assertThatThrownBy(() -> new UserProfile(
                1L, 7L, null, null, null, List.of("ok", "  "), null, NOW))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("空白元素");
    }

    @Test
    @DisplayName("列表做防御性拷贝：外部修改不影响领域对象")
    void listIsDefensivelyCopied() {
        List<String> mutable = new ArrayList<>();
        mutable.add("Backend");
        UserProfile profile = new UserProfile(1L, 7L, null, null, null, mutable, null, NOW);

        mutable.add("Frontend");

        assertThat(profile.targetRoles()).containsExactly("Backend");
    }

    @Test
    @DisplayName("空列表归一为 null（避免 NULL 与 '[]' 两个真相）")
    void emptyList_becomesNull() {
        UserProfile profile = new UserProfile(1L, 7L, null, null, null, List.of(), List.of(), NOW);

        assertThat(profile.targetRoles()).isNull();
        assertThat(profile.workplacePrefs()).isNull();
    }

    @Test
    @DisplayName("字段数量守卫：UserProfile 8 列（不含 years_experience）、User 6 列（含 status）")
    void modelFieldCountsAreGuarded() {
        // UserProfile：years_experience 属【暂缓】（E.2-B1 D-5），故 8 个组件不含它
        assertThat(UserProfile.class.getRecordComponents()).hasSize(8);

        // User：status 已裁决并建模（E.2-B2），组件数 5 → 6；这是有意的显式变更
        assertThat(User.class.getRecordComponents()).hasSize(6);
        assertThat(java.util.Arrays.stream(User.class.getRecordComponents())
                .map(java.lang.reflect.RecordComponent::getName)
                .toList())
                .contains("status")
                // password_hash 已定算法（Argon2id）但仍不进领域模型
                .doesNotContain("passwordHash");
    }
}
