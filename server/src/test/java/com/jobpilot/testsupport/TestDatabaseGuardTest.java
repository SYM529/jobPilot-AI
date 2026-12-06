package com.jobpilot.testsupport;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * {@link TestDatabaseGuard} 的纯单元测试（E.19-B0）。
 *
 * <p><b>不连库</b>：全部用例只向纯函数传字符串/整数，不建立任何连接、不启动 Spring 上下文，
 * 因此可在无 Docker、无 MySQL 的环境下完整执行。
 *
 * <p>覆盖任务书 §5.5 要求的 12 个场景：缺失、空、非数字、越界、3306、3307、3308、
 * 指纹缺失、指纹不匹配、库名不匹配、服务端端口不一致、配置缺失不回退。
 */
class TestDatabaseGuardTest {

    // ---------------- DB_PORT 必填与格式 ----------------

    @Test
    @DisplayName("DB_PORT 缺失 → 拒绝（TEST_DB_PORT_REQUIRED，不回退 3307）")
    void missingPortIsRejected() {
        assertThatThrownBy(() -> TestDatabaseGuard.requireHostPort(null))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("TEST_DB_PORT_REQUIRED")
                .hasMessageContaining(
                        "DB_PORT must be explicitly configured for JDBC integration tests.");
    }

    @Test
    @DisplayName("DB_PORT 为空/空白 → 拒绝（视同缺失）")
    void blankPortIsRejected() {
        assertThatThrownBy(() -> TestDatabaseGuard.requireHostPort(""))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("TEST_DB_PORT_REQUIRED");
        assertThatThrownBy(() -> TestDatabaseGuard.requireHostPort("   "))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("TEST_DB_PORT_REQUIRED");
    }

    @Test
    @DisplayName("DB_PORT 非数字 → 拒绝（TEST_DB_PORT_INVALID）")
    void nonNumericPortIsRejected() {
        assertThatThrownBy(() -> TestDatabaseGuard.requireHostPort("33O8"))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("TEST_DB_PORT_INVALID");
        assertThatThrownBy(() -> TestDatabaseGuard.requireHostPort("3308.0"))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("TEST_DB_PORT_INVALID");
    }

    @Test
    @DisplayName("DB_PORT 超出 1..65535 → 拒绝（TEST_DB_PORT_INVALID）")
    void outOfRangePortIsRejected() {
        for (String value : new String[] {"0", "-1", "65536", "70000"}) {
            assertThatThrownBy(() -> TestDatabaseGuard.requireHostPort(value))
                    .as("port=%s", value)
                    .isInstanceOf(IllegalStateException.class)
                    .hasMessageContaining("TEST_DB_PORT_INVALID");
        }
    }

    // ---------------- 端口白名单 ----------------

    @Test
    @DisplayName("DB_PORT=3306（本机 MySQL80）→ 拒绝")
    void port3306IsRejected() {
        assertThatThrownBy(() -> TestDatabaseGuard.requireHostPort("3306"))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("TEST_DB_PORT_NOT_ALLOWED");
    }

    @Test
    @DisplayName("DB_PORT=3307（开发库）→ 拒绝，且消息指明禁止")
    void port3307IsRejected() {
        assertThatThrownBy(() -> TestDatabaseGuard.requireHostPort("3307"))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("TEST_DB_PORT_NOT_ALLOWED")
                .hasMessageContaining("3308");
    }

    @Test
    @DisplayName("DB_PORT=3308（独立测试实例）→ 通过并原样返回")
    void port3308IsAccepted() {
        assertThat(TestDatabaseGuard.requireHostPort("3308"))
                .isEqualTo(TestDatabaseGuard.ALLOWED_HOST_PORT)
                .isEqualTo(3308);
        assertThat(TestDatabaseGuard.requireHostPort(" 3308 ")).isEqualTo(3308);
    }

    // ---------------- 库名 ----------------

    @Test
    @DisplayName("库名为业务库 jobpilot → 拒绝")
    void businessSchemaIsRejected() {
        assertThatThrownBy(() -> TestDatabaseGuard.requireSchema("jobpilot"))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("TEST_DB_SCHEMA_INVALID");
    }

    @Test
    @DisplayName("库名为其它 *_test → 拒绝（必须精确等于 jobpilot_test）")
    void otherTestSchemaIsRejected() {
        assertThatThrownBy(() -> TestDatabaseGuard.requireSchema("other_test"))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("TEST_DB_SCHEMA_MISMATCH");
    }

    @Test
    @DisplayName("库名为空（URL 未带库名）→ 拒绝")
    void missingSchemaIsRejected() {
        assertThatThrownBy(() -> TestDatabaseGuard.requireSchema(null))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("TEST_DB_SCHEMA_MISSING");
        assertThatThrownBy(() -> TestDatabaseGuard.requireSchema("  "))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("TEST_DB_SCHEMA_MISSING");
    }

    @Test
    @DisplayName("库名为 jobpilot_test → 通过")
    void expectedSchemaIsAccepted() {
        assertThat(TestDatabaseGuard.requireSchema(TestDatabaseGuard.REQUIRED_SCHEMA))
                .isEqualTo("jobpilot_test");
    }

    // ---------------- 实例指纹 ----------------

    @Test
    @DisplayName("预期指纹缺失（未配置 TEST_DB_SERVER_UUID）→ 拒绝")
    void missingExpectedFingerprintIsRejected() {
        assertThatThrownBy(() -> TestDatabaseGuard.requireFingerprint(null, "uuid-actual"))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("TEST_DB_FINGERPRINT_REQUIRED");
        assertThatThrownBy(() -> TestDatabaseGuard.requireFingerprint("  ", "uuid-actual"))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("TEST_DB_FINGERPRINT_REQUIRED");
    }

    @Test
    @DisplayName("实际指纹缺失 → 拒绝")
    void missingActualFingerprintIsRejected() {
        assertThatThrownBy(() -> TestDatabaseGuard.requireFingerprint("uuid-expected", null))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("TEST_DB_FINGERPRINT_MISSING");
    }

    @Test
    @DisplayName("指纹不匹配（连到了别的实例）→ 拒绝")
    void mismatchedFingerprintIsRejected() {
        assertThatThrownBy(() -> TestDatabaseGuard.requireFingerprint("uuid-expected", "uuid-other"))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("TEST_DB_FINGERPRINT_MISMATCH");
    }

    @Test
    @DisplayName("指纹一致（大小写/空白不敏感）→ 通过")
    void matchingFingerprintIsAccepted() {
        TestDatabaseGuard.requireFingerprint("AAAA-BBBB", " aaaa-bbbb ");
    }

    @Test
    @DisplayName("可选 hostname：未配置则跳过；配置则必须一致")
    void hostnameCheckIsOptionalButEnforcedWhenProvided() {
        TestDatabaseGuard.requireHostname(null, "any-host");
        TestDatabaseGuard.requireHostname("  ", "any-host");
        assertThatThrownBy(() -> TestDatabaseGuard.requireHostname("expect-host", "other-host"))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("TEST_DB_HOSTNAME_MISMATCH");
        assertThatThrownBy(() -> TestDatabaseGuard.requireHostname("expect-host", null))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("TEST_DB_HOSTNAME_MISSING");
    }

    // ---------------- 端口一致性（@@port） ----------------

    @Test
    @DisplayName("服务端 @@port 不是容器端口 3306 → 拒绝（宿主端口被映射到了别的实例）")
    void serverPortMismatchIsRejected() {
        assertThatThrownBy(() -> TestDatabaseGuard.requireServerPort(3307))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("TEST_DB_SERVER_PORT_MISMATCH");
        assertThatThrownBy(() -> TestDatabaseGuard.requireServerPort(null))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("TEST_DB_SERVER_PORT_MISSING");
        TestDatabaseGuard.requireServerPort(3306);
    }

    // ---------------- 不回退、不泄露 ----------------

    @Test
    @DisplayName("配置缺失时明确失败，绝不回退到 3307 或自动尝试其它端口")
    void missingConfigNeverFallsBack() {
        assertThatThrownBy(() -> TestDatabaseGuard.requireHostPort(null))
                .hasMessageContaining("TEST_DB_PORT_REQUIRED");

        // 白名单本身不含开发库端口：3307 永远不可能被"默认"选中
        assertThat(TestDatabaseGuard.ALLOWED_HOST_PORT).isNotEqualTo(3307).isNotEqualTo(3306);
        assertThat(TestDatabaseGuard.REQUIRED_SCHEMA).isEqualTo("jobpilot_test");
        assertThat(TestDatabases.SCHEMA).isEqualTo(TestDatabaseGuard.REQUIRED_SCHEMA);
    }

    @Test
    @DisplayName("真实入口：未配置 DB_PORT 时 url() 直接抛异常，不生成指向 3307 的连接串")
    void urlFailsFastWhenPortIsMissing() {
        org.junit.jupiter.api.Assumptions.assumeTrue(
                System.getenv("DB_PORT") == null,
                "本机已设置 DB_PORT，跳过该环境相关断言（避免把机器状态当成产品行为）");

        assertThatThrownBy(TestDatabases::url)
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("TEST_DB_PORT_REQUIRED")
                .hasMessageNotContaining(":3307/");
    }

    @Test
    @DisplayName("异常消息不含任何凭据字段")
    void errorMessagesContainNoCredentials() {        String[] messages = new String[] {
                captureMessage(() -> TestDatabaseGuard.requireHostPort(null)),
                captureMessage(() -> TestDatabaseGuard.requireHostPort("abc")),
                captureMessage(() -> TestDatabaseGuard.requireHostPort("3307")),
                captureMessage(() -> TestDatabaseGuard.requireSchema("jobpilot")),
                captureMessage(() -> TestDatabaseGuard.requireFingerprint(null, "x")),
                captureMessage(() -> TestDatabaseGuard.requireFingerprint("x", "y")),
        };
        for (String message : messages) {
            assertThat(message).doesNotContainIgnoringCase("password")
                    .doesNotContainIgnoringCase("passwd")
                    .doesNotContain("jdbc:mysql");
        }
    }

    private static String captureMessage(Runnable action) {
        try {
            action.run();
            throw new AssertionError("expected IllegalStateException");
        } catch (IllegalStateException ex) {
            return ex.getMessage();
        }
    }
}
