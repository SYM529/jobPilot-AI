package com.jobpilot.config;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * {@link DatabaseVersionGuard} 纯函数单元测试（E.1-A2）。
 *
 * <p>覆盖 ADR-003 §3 与 §5 的两类硬检查，共 14 个边界用例：
 * <ul>
 *   <li>MySQL 版本断言：{@code major == 8 && minor == 4 && patch >= 13}，共 10 例；</li>
 *   <li>连接池会话时区断言：仅接受字面 {@code +00:00}，共 4 例。</li>
 * </ul>
 *
 * <p>本测试**不启动 Spring 上下文、不连接数据库**，仅验证纯函数行为，
 * 因此可在无数据库环境下执行。真实连接与启动门行为由
 * {@link com.jobpilot.JobPilotApplicationTests} 的上下文加载覆盖。
 *
 * <p>测试预期严格对齐已验收的实现，不以修改生产代码来迁就测试。
 */
class DatabaseVersionGuardTest {

    // ------------------------------------------------------------------
    // 一、MySQL 版本断言（10 例）
    // ------------------------------------------------------------------

    @Test
    @DisplayName("版本 8.4.13：接受（恰好命中最低补丁版本）")
    void version_8_4_13_isAccepted() {
        int[] parsed = DatabaseVersionGuard.parseAndValidateVersion("8.4.13");

        assertThat(parsed).containsExactly(8, 4, 13);
    }

    @Test
    @DisplayName("版本 8.4.14：接受（补丁高于最低要求）")
    void version_8_4_14_isAccepted() {
        int[] parsed = DatabaseVersionGuard.parseAndValidateVersion("8.4.14");

        assertThat(parsed).containsExactly(8, 4, 14);
    }

    @Test
    @DisplayName("版本 8.4.12：拒绝（补丁不足）")
    void version_8_4_12_isRejected() {
        assertThatThrownBy(() -> DatabaseVersionGuard.parseAndValidateVersion("8.4.12"))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("版本不符合要求");
    }

    @Test
    @DisplayName("版本 8.3.9：拒绝（次版本不符）")
    void version_8_3_9_isRejected() {
        assertThatThrownBy(() -> DatabaseVersionGuard.parseAndValidateVersion("8.3.9"))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("版本不符合要求");
    }

    @Test
    @DisplayName("版本 8.5.0：拒绝（次版本不符，防止跨小版本漂移）")
    void version_8_5_0_isRejected() {
        assertThatThrownBy(() -> DatabaseVersionGuard.parseAndValidateVersion("8.5.0"))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("版本不符合要求");
    }

    @Test
    @DisplayName("版本 9.0.0：拒绝（主版本不符）")
    void version_9_0_0_isRejected() {
        assertThatThrownBy(() -> DatabaseVersionGuard.parseAndValidateVersion("9.0.0"))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("版本不符合要求");
    }

    @Test
    @DisplayName("版本 abc：拒绝（非数字，无法解析）")
    void version_nonNumeric_isRejected() {
        assertThatThrownBy(() -> DatabaseVersionGuard.parseAndValidateVersion("abc"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("无法解析");
    }

    @Test
    @DisplayName("版本 空字符串：拒绝（无法校验）")
    void version_empty_isRejected() {
        assertThatThrownBy(() -> DatabaseVersionGuard.parseAndValidateVersion(""))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("为空");
    }

    @Test
    @DisplayName("版本 8.4：拒绝（段数不足，必须三段）")
    void version_twoSegments_isRejected() {
        assertThatThrownBy(() -> DatabaseVersionGuard.parseAndValidateVersion("8.4"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("无法解析");
    }

    @Test
    @DisplayName("版本 8.4.13-log：接受（允许发行版后缀，按前缀解析）")
    void version_withSuffix_isAccepted() {
        int[] parsed = DatabaseVersionGuard.parseAndValidateVersion("8.4.13-log");

        assertThat(parsed).containsExactly(8, 4, 13);
    }

    // ------------------------------------------------------------------
    // 二、连接池会话时区断言（4 例）
    // ------------------------------------------------------------------

    @Test
    @DisplayName("时区 +00:00：接受（ADR-003 要求的字面值）")
    void timeZone_plusZero_isAccepted() {
        assertThatCode(() -> DatabaseVersionGuard.assertSessionTimeZone("+00:00"))
                .doesNotThrowAnyException();
    }

    @Test
    @DisplayName("时区 SYSTEM：拒绝（取值随宿主机漂移，不可作为基准）")
    void timeZone_system_isRejected() {
        assertThatThrownBy(() -> DatabaseVersionGuard.assertSessionTimeZone("SYSTEM"))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("必须为字面");
    }

    @Test
    @DisplayName("时区 +08:00：拒绝（非 UTC 基准）")
    void timeZone_plusEight_isRejected() {
        assertThatThrownBy(() -> DatabaseVersionGuard.assertSessionTimeZone("+08:00"))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("必须为字面");
    }

    @Test
    @DisplayName("时区 null：拒绝（查询异常或返回 NULL 均须失败）")
    void timeZone_null_isRejected() {
        assertThatThrownBy(() -> DatabaseVersionGuard.assertSessionTimeZone(null))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("NULL");
    }
}
