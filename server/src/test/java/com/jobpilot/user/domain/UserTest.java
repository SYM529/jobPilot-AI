package com.jobpilot.user.domain;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Instant;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * {@link User} 领域校验测试（E.2-B1 / E.2-B7）。
 *
 * <p>不启动 Spring 上下文、不连库，纯值对象校验。
 */
class UserTest {

    private static final Instant NOW = Instant.parse("2026-11-26T14:00:00Z");

    @Test
    @DisplayName("合法输入：保留首尾空白去除后的值")
    void validUser_trimsFields() {
        User user = new User(1L, "  Someone@Example.com  ", "  张三  ", UserStatus.ACTIVE, NOW, null);

        assertThat(user.email()).isEqualTo("Someone@Example.com");
        assertThat(user.displayName()).isEqualTo("张三");
        assertThat(user.isDeleted()).isFalse();
    }

    @Test
    @DisplayName("id 必须为正：0 与负数均拒绝（有符号 BIGINT，ADR-002 §2）")
    void id_mustBePositive() {
        assertThatThrownBy(() -> new User(0L, "a@b.co", "n", UserStatus.ACTIVE, NOW, null))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new User(-1L, "a@b.co", "n", UserStatus.ACTIVE, NOW, null))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    @DisplayName("email 格式非法：拒绝")
    void email_invalidFormat_isRejected() {
        assertThatThrownBy(() -> new User(1L, "not-an-email", "n", UserStatus.ACTIVE, NOW, null))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("格式");
        assertThatThrownBy(() -> new User(1L, "a@b", "n", UserStatus.ACTIVE, NOW, null))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    @DisplayName("email 超长（>254）：拒绝")
    void email_tooLong_isRejected() {
        String local = "a".repeat(250);
        String email = local + "@b.co";

        assertThatThrownBy(() -> new User(1L, email, "n", UserStatus.ACTIVE, NOW, null))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("长度");
    }

    @Test
    @DisplayName("email 为空白：拒绝")
    void email_blank_isRejected() {
        assertThatThrownBy(() -> new User(1L, "   ", "n", UserStatus.ACTIVE, NOW, null))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    @DisplayName("displayName 空白（含仅空格）：拒绝")
    void displayName_blank_isRejected() {
        assertThatThrownBy(() -> new User(1L, "a@b.co", "   ", UserStatus.ACTIVE, NOW, null))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    @DisplayName("displayName 超长（>64）：拒绝")
    void displayName_tooLong_isRejected() {
        assertThatThrownBy(() -> new User(1L, "a@b.co", "n".repeat(65), UserStatus.ACTIVE, NOW, null))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("64");
    }

    @Test
    @DisplayName("createdAt 为 null：拒绝（G-T8 要求 NOT NULL）")
    void createdAt_null_isRejected() {
        assertThatThrownBy(() -> new User(1L, "a@b.co", "n", UserStatus.ACTIVE, null, null))
                .isInstanceOf(NullPointerException.class);
    }

    @Test
    @DisplayName("deletedAt 非空：判定为已软删除")
    void deletedAt_set_marksDeleted() {
        User user = new User(1L, "a@b.co", "n", UserStatus.ACTIVE, NOW, NOW.plusSeconds(60));

        assertThat(user.isDeleted()).isTrue();
    }

    // ------------------------------------------------------------------
    // status（E.2-B2：Q-03 裁决后的建模）
    // ------------------------------------------------------------------

    @Test
    @DisplayName("status 为 null：拒绝（对应列 NOT NULL）")
    void status_null_isRejected() {
        assertThatThrownBy(() -> new User(1L, "a@b.co", "n", null, NOW, null))
                .isInstanceOf(NullPointerException.class)
                .hasMessageContaining("status");
    }

    @Test
    @DisplayName("status 原样保留：active / disabled 均可表达")
    void status_isPreserved() {
        User active = new User(1L, "a@b.co", "n", UserStatus.ACTIVE, NOW, null);
        User disabled = new User(1L, "a@b.co", "n", UserStatus.DISABLED, NOW, null);

        assertThat(active.status()).isEqualTo(UserStatus.ACTIVE);
        assertThat(disabled.status()).isEqualTo(UserStatus.DISABLED);
    }

    @Test
    @DisplayName("status 落库值：小写下划线形式，与 CHECK 约束一致")
    void status_dbValues() {
        assertThat(UserStatus.ACTIVE.dbValue()).isEqualTo("active");
        assertThat(UserStatus.DISABLED.dbValue()).isEqualTo("disabled");
        assertThat(UserStatus.values()).hasSize(2);
    }

    @Test
    @DisplayName("不存在的状态值：拒绝（不得静默回落为 active）")
    void status_unknownValue_isRejected() {
        assertThatThrownBy(() -> UserStatus.fromDbValue("deleted"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("未知的用户状态");
        assertThatThrownBy(() -> UserStatus.fromDbValue(""))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> UserStatus.fromDbValue(null))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("null");
    }

    @Test
    @DisplayName("状态值大小写敏感：\"ACTIVE\" 不是合法落库值（不做容错）")
    void status_isCaseSensitive() {
        assertThatThrownBy(() -> UserStatus.fromDbValue("ACTIVE"))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> UserStatus.fromDbValue(" active "))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    @DisplayName("合法落库值可解析回枚举（往返一致）")
    void status_fromDbValue_roundTrips() {
        for (UserStatus status : UserStatus.values()) {
            assertThat(UserStatus.fromDbValue(status.dbValue())).isEqualTo(status);
        }
    }

    @Test
    @DisplayName("删除态与停止用是两件事：disabled + deletedAt 可同时存在（故不设 deleted 状态）")
    void statusAndDeletion_areIndependent() {
        User disabledAndDeleted = new User(
                1L, "a@b.co", "n", UserStatus.DISABLED, NOW, NOW.plusSeconds(60));

        assertThat(disabledAndDeleted.status()).isEqualTo(UserStatus.DISABLED);
        assertThat(disabledAndDeleted.isDeleted()).isTrue();
        // 若把删除也做成状态，这一行就无法表达——只能二选一
    }
}
