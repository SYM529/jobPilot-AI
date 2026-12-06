package com.jobpilot.testsupport;

/**
 * 测试数据库连接的<b>纯函数</b>安全校验（E.19-B0）。
 *
 * <h2>为什么需要这一层</h2>
 * <p>E.19-A-R 之前，{@link TestDatabases} 在 {@code DB_PORT} 缺失时静默回退到
 * {@code 3307}（开发库端口）。忘记设置环境变量的后果不是"测试跳过"，而是
 * <b>把测试写入打进了开发库的同名 schema</b>。本类把这条回退路径彻底移除：
 *
 * <ul>
 *   <li>{@code DB_PORT} 必须显式提供，缺失/空白/非数字/越界一律拒绝；</li>
 *   <li>只允许 {@link #ALLOWED_HOST_PORT}（3308，E.19-A-R 独立测试实例）；</li>
 *   <li>连接后校验实例指纹（{@code @@server_uuid}）、容器内端口与库名。</li>
 * </ul>
 *
 * <h2>为什么不在这里连库</h2>
 * <p>本类只做字符串/整数判定，<b>不持有连接、不执行 SQL</b>，因此可以被纯单元测试
 * 完整覆盖（不触发任何网络或数据库行为）。真正的指纹查询在
 * {@link TestDatabases#verifyTarget(java.sql.Connection)} 中完成，只负责取数并委托本类判定。
 *
 * <h2>错误码约定</h2>
 * <p>异常消息以 {@code TEST_DB_*} 开头，便于在 CI 日志中一眼定位；消息中
 * <b>不含任何凭据</b>（不输出用户名、口令、连接串中的认证部分）。
 *
 * @see TestDatabases
 */
public final class TestDatabaseGuard {

    /**
     * 唯一允许的宿主端口：E.19-A-R 独立测试实例（{@code 3308 -> 容器 3306}）。
     *
     * <p>3306 是本机 MySQL80（8.0，非 ADR-003 版本）；3307 是开发库。
     * 二者均<b>禁止</b>作为测试目标。
     */
    public static final int ALLOWED_HOST_PORT = 3308;

    /** 测试容器内部监听端口（compose 映射 {@code 3308:3306}）。 */
    public static final int EXPECTED_SERVER_PORT = 3306;

    /** 测试专用库名（与业务库 {@code jobpilot} 物理隔离）。 */
    public static final String REQUIRED_SCHEMA = "jobpilot_test";

    private TestDatabaseGuard() {
    }

    /**
     * 校验并返回 {@code DB_PORT}。
     *
     * @param rawPort 原始环境变量值，允许为 {@code null}
     * @return 合法的宿主端口（恒为 {@link #ALLOWED_HOST_PORT}）
     * @throws IllegalStateException 缺失/空白（{@code TEST_DB_PORT_REQUIRED}）、
     *                               非数字或越界（{@code TEST_DB_PORT_INVALID}）、
     *                               不在白名单（{@code TEST_DB_PORT_NOT_ALLOWED}）
     */
    public static int requireHostPort(String rawPort) {
        if (rawPort == null || rawPort.isBlank()) {
            throw new IllegalStateException(
                    "TEST_DB_PORT_REQUIRED: DB_PORT must be explicitly configured for JDBC integration tests.");
        }
        String trimmed = rawPort.trim();
        int port;
        try {
            port = Integer.parseInt(trimmed);
        } catch (NumberFormatException ex) {
            throw new IllegalStateException(
                    "TEST_DB_PORT_INVALID: DB_PORT must be a number, got '" + trimmed + "'");
        }
        if (port < 1 || port > 65535) {
            throw new IllegalStateException(
                    "TEST_DB_PORT_INVALID: DB_PORT must be within 1..65535, got " + port);
        }
        requireAllowedPort(port);
        return port;
    }

    /**
     * 端口白名单校验：只允许 {@link #ALLOWED_HOST_PORT}。
     *
     * @param port 已解析的端口
     * @throws IllegalStateException 非白名单端口（{@code TEST_DB_PORT_NOT_ALLOWED}）
     */
    public static void requireAllowedPort(int port) {
        if (port != ALLOWED_HOST_PORT) {
            throw new IllegalStateException(
                    "TEST_DB_PORT_NOT_ALLOWED: JDBC integration tests may only target port "
                            + ALLOWED_HOST_PORT + " (dedicated test instance), got " + port
                            + "; connecting to the local MySQL (3306) or the dev database (3307) is forbidden.");
        }
    }

    /**
     * 校验实际连接的库名。
     *
     * <p>两道判定：① 必须以 {@code _test} 结尾且不是业务库；② 必须精确等于
     * {@link #REQUIRED_SCHEMA}——仅看后缀不足以排除"另一个 *_test 库"。
     *
     * @param actualSchema {@code SELECT DATABASE()} 的结果
     * @return 原值（便于链式使用）
     * @throws IllegalStateException 为空、不符合命名约定或与约定不符
     */
    public static String requireSchema(String actualSchema) {
        if (actualSchema == null || actualSchema.isBlank()) {
            throw new IllegalStateException(
                    "TEST_DB_SCHEMA_MISSING: connection reports no current database; "
                            + "the JDBC URL must name " + REQUIRED_SCHEMA + ".");
        }
        if (!actualSchema.endsWith("_test") || "jobpilot".equals(actualSchema)) {
            throw new IllegalStateException(
                    "TEST_DB_SCHEMA_INVALID: only '*_test' schemas may be used by tests, got '"
                            + actualSchema + "'.");
        }
        if (!REQUIRED_SCHEMA.equals(actualSchema)) {
            throw new IllegalStateException(
                    "TEST_DB_SCHEMA_MISMATCH: expected '" + REQUIRED_SCHEMA + "', got '"
                            + actualSchema + "'.");
        }
        return actualSchema;
    }

    /**
     * 校验服务端内部端口，防止"宿主 3308 映射到别的 MySQL"这类错配。
     *
     * @param serverPort {@code SELECT @@port} 的结果
     * @throws IllegalStateException 缺失或不等于 {@link #EXPECTED_SERVER_PORT}
     */
    public static void requireServerPort(Integer serverPort) {
        if (serverPort == null) {
            throw new IllegalStateException(
                    "TEST_DB_SERVER_PORT_MISSING: server did not report @@port.");
        }
        if (serverPort != EXPECTED_SERVER_PORT) {
            throw new IllegalStateException(
                    "TEST_DB_SERVER_PORT_MISMATCH: expected container port " + EXPECTED_SERVER_PORT
                            + ", got " + serverPort + " — the host port is mapped to an unexpected instance.");
        }
    }

    /**
     * 实例指纹校验：{@code @@server_uuid} 必须与 E.19-B1 登记的预期值一致。
     *
     * <p>预期值<b>只能来自环境变量</b>（{@code TEST_DB_SERVER_UUID}），代码中不存在任何
     * 硬编码的"已知 UUID"——否则任何人都能用一个固定值绕过检查。
     *
     * @param expectedServerUuid 预期指纹（来自环境变量）
     * @param actualServerUuid   实际指纹（来自 {@code SELECT @@server_uuid}）
     * @throws IllegalStateException 预期缺失（{@code TEST_DB_FINGERPRINT_REQUIRED}）、
     *                               实际缺失（{@code TEST_DB_FINGERPRINT_MISSING}）、
     *                               不一致（{@code TEST_DB_FINGERPRINT_MISMATCH}）
     */
    public static void requireFingerprint(String expectedServerUuid, String actualServerUuid) {
        if (expectedServerUuid == null || expectedServerUuid.isBlank()) {
            throw new IllegalStateException(
                    "TEST_DB_FINGERPRINT_REQUIRED: TEST_DB_SERVER_UUID must be provided with the "
                            + "fingerprint recorded from the dedicated test instance (E.19-B1).");
        }
        if (actualServerUuid == null || actualServerUuid.isBlank()) {
            throw new IllegalStateException(
                    "TEST_DB_FINGERPRINT_MISSING: server did not report @@server_uuid.");
        }
        if (!expectedServerUuid.trim().equalsIgnoreCase(actualServerUuid.trim())) {
            throw new IllegalStateException(
                    "TEST_DB_FINGERPRINT_MISMATCH: connected MySQL instance is not the expected test "
                            + "instance (server_uuid differs). Refusing to run against it.");
        }
    }

    /**
     * 可选的宿主名校验：环境变量 {@code TEST_DB_HOSTNAME} 存在时才比对（容器 hostname 唯一）。
     *
     * @param expectedHostname 预期容器 hostname
     * @param actualHostname   实际 {@code @@hostname}
     * @throws IllegalStateException 实际缺失或不一致
     */
    public static void requireHostname(String expectedHostname, String actualHostname) {
        if (expectedHostname == null || expectedHostname.isBlank()) {
            return;
        }
        if (actualHostname == null || actualHostname.isBlank()) {
            throw new IllegalStateException(
                    "TEST_DB_HOSTNAME_MISSING: server did not report @@hostname.");
        }
        if (!expectedHostname.trim().equals(actualHostname.trim())) {
            throw new IllegalStateException(
                    "TEST_DB_HOSTNAME_MISMATCH: expected '" + expectedHostname.trim()
                            + "', got '" + actualHostname.trim() + "'.");
        }
    }
}
