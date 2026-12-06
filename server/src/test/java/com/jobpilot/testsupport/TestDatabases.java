package com.jobpilot.testsupport;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;

import javax.sql.DataSource;

import org.springframework.jdbc.datasource.DriverManagerDataSource;

/**
 * JDBC 集成测试的<b>唯一</b>连接目标定义（E.7-F-F-C 建立，E.19-B0 加固）。
 *
 * <h2>为什么要有这个类</h2>
 * 修复前，5 个仓储测试用 {@code env("DB_NAME", "jobpilot")} 拼连接串：
 * 跑测试时环境里恰好设了 {@code DB_NAME=jobpilot}，于是集成测试直接写进了<b>业务库</b>，
 * 把干净基线污染成 users=38 之类的残留。教训是——<b>测试库名绝不能来自可能指向主库的环境变量</b>。
 *
 * <h2>E.19-B0 加固：取消 3307 静默回退</h2>
 * <p>此前 {@code DB_PORT} 缺失时默认 {@code 3307}（开发库端口）。忘记设置环境变量的后果
 * 不是"测试跳过"，而是<b>把测试写入打进开发库的同名 schema</b>。现在：
 * <ul>
 *   <li>{@code DB_PORT} <b>必须显式提供</b>，缺失/空白/非数字/越界立即失败（{@link TestDatabaseGuard}）；
 *       集成测试探测统一走 {@link #reachable()}：<b>未配置</b>视为未启用并返回 {@code false}（跳过），
 *       一旦配置了非法值仍 fail-closed 抛异常；</li>
 *   <li>只允许宿主端口 <b>3308</b>——E.19-A-R 建立的独立测试实例；3306/3307 一律拒绝；</li>
 *   <li>连接建立后<b>立即</b>校验实例指纹（{@code @@server_uuid}）、容器内端口（{@code @@port}）
 *       与实际库名（{@code DATABASE()}），任一不符即断开并失败；</li>
 *   <li>指纹校验发生在 {@code getConnection()} 内，<b>早于任何测试数据写入</b>。</li>
 * </ul>
 *
 * <h2>规则</h2>
 * <ul>
 *   <li>库名 {@link #SCHEMA} 为<b>编译期常量</b>，不接受任何环境变量覆盖；</li>
 *   <li>{@code DB_HOST} 允许用环境变量覆盖（不同机器地址不同），默认 {@code 127.0.0.1}；
 *       {@code DB_PORT} <b>无默认值</b>；</li>
 *   <li>预期指纹 {@code TEST_DB_SERVER_UUID} 必须显式提供（E.19-B1 实测登记），代码中无硬编码值；</li>
 *   <li>生产配置（{@code application.yml} 的 {@code spring.datasource}）完全不读本类，
 *       开发环境不会被"误连"到测试库；本类也不读取 {@code application.yml}；</li>
 *   <li>类加载时做一次自卫检查：库名必须以 {@code _test} 结尾，否则直接失败——
 *       防止将来有人把 {@link #SCHEMA} 改成 {@code jobpilot} 又悄悄跑一遍。</li>
 * </ul>
 *
 * <h2>必需的环境变量（E.19-B1 执行前提）</h2>
 * <pre>
 * DB_PORT=3308                 # 必填，唯一允许值
 * TEST_DB_SERVER_UUID=...      # 必填，测试实例的 @@server_uuid
 * DB_HOST=127.0.0.1            # 可选，默认 127.0.0.1
 * TEST_DB_HOSTNAME=...         # 可选，提供则比对 @@hostname
 * DB_USER / DB_PASSWORD        # 可选，默认 root / 空
 * </pre>
 */
public final class TestDatabases {

    /** 集成测试专用库（与业务库 {@code jobpilot} 物理隔离）。 */
    public static final String SCHEMA = TestDatabaseGuard.REQUIRED_SCHEMA;

    /** 指纹查询语句：一条往返取齐四项，避免多次往返带来的时序噪声。 */
    private static final String FINGERPRINT_SQL =
            "SELECT DATABASE(), @@server_uuid, @@hostname, @@port";

    static {
        if (!SCHEMA.endsWith("_test") || "jobpilot".equals(SCHEMA)) {
            throw new IllegalStateException(
                    "集成测试库名必须以 _test 结尾且不得为业务库，当前为：" + SCHEMA);
        }
    }

    private TestDatabases() {
    }

    /**
     * 测试库连接串：库名固定、主机可覆盖、<b>端口必须显式提供</b>。
     *
     * @throws IllegalStateException {@code DB_PORT} 缺失/非法/非白名单（不静默回退）
     */
    public static String url() {
        return "jdbc:mysql://" + host() + ":" + port()
                + "/" + SCHEMA
                + "?connectionTimeZone=SERVER&useSSL=false&allowPublicKeyRetrieval=true";
    }

    /** 已校验的宿主端口（恒为 3308）。 */
    public static int port() {
        return TestDatabaseGuard.requireHostPort(System.getenv("DB_PORT"));
    }

    public static String host() {
        return env("DB_HOST", "127.0.0.1");
    }

    public static String user() {
        return env("DB_USER", "root");
    }

    public static String password() {
        return env("DB_PASSWORD", "");
    }

    /**
     * 新的 {@link DataSource}（Spring JDBC 用）。
     *
     * <p>返回的包装在首次取连接时完成指纹校验（见 {@link VerifiedTestDataSource}），
     * 因此测试类无需记得"先校验再写"。
     */
    public static DataSource dataSource() {
        DriverManagerDataSource driverManager = new DriverManagerDataSource();
        driverManager.setDriverClassName("com.mysql.cj.jdbc.Driver");
        driverManager.setUrl(url());
        driverManager.setUsername(user());
        driverManager.setPassword(password());
        return verified(driverManager);
    }

    /** 把任意数据源包装成"取连接即校验"的形式（供自建 SimpleDriverDataSource 的测试复用）。 */
    public static DataSource verified(DataSource target) {
        return new VerifiedTestDataSource(target);
    }

    /** 独立物理连接（探测/持锁等需要裸连接时用）；连接后立即校验指纹，失败即关闭。 */
    public static Connection openConnection() throws SQLException {
        DriverManager.setLoginTimeout(3);
        Connection connection = DriverManager.getConnection(url(), user(), password());
        try {
            verifyTarget(connection);
            return connection;
        } catch (RuntimeException | SQLException ex) {
            try {
                connection.close();
            } catch (SQLException ignored) {
                // 关闭失败不掩盖原始异常
            }
            throw ex;
        }
    }

    /** {@code DB_PORT} 是否已显式配置（非空白）。 */
    public static boolean configured() {
        String raw = System.getenv("DB_PORT");
        return raw != null && !raw.isBlank();
    }

    /**
     * 探测测试库是否可达（集成测试的统一跳过入口）。
     *
     * <p>语义区分（E.19-B0 明确，E.22 起统一）：
     * <ul>
     *   <li><b>未配置</b>（{@code DB_PORT} 缺失/空白）→ 返回 {@code false}，
     *       由调用方以 {@code Assumptions} 记为 SKIPPED（集成测试未启用）；</li>
     *   <li><b>配置非法</b>（{@code DB_PORT} 非 3308、指纹变量缺失、连到了别的实例）
     *       → <b>抛异常</b>，测试失败，绝不"跳过"；</li>
     *   <li><b>配置合法但实例不可达</b>（容器没起）→ 返回 {@code false}，记为 SKIPPED。</li>
     * </ul>
     */
    public static boolean reachable() {
        if (!configured()) {
            return false;
        }
        port();
        try (Connection ignored = openConnection()) {
            return true;
        } catch (IllegalStateException ex) {
            throw ex;
        } catch (Exception ex) {
            return false;
        }
    }

    /**
     * 校验连接目标的实例指纹（库名、容器内端口、{@code server_uuid}、可选 hostname）。
     *
     * <p>由 {@link VerifiedTestDataSource} 在 {@code getConnection()} 内调用，
     * 因而发生在任何测试 SQL 之前。异常类型统一为 {@link IllegalStateException}（{@code TEST_DB_*} 前缀）。
     */
    static void verifyTarget(Connection connection) throws SQLException {
        String schema;
        String serverUuid;
        String hostname;
        int serverPort;
        try (Statement statement = connection.createStatement();
             ResultSet rs = statement.executeQuery(FINGERPRINT_SQL)) {
            if (!rs.next()) {
                throw new IllegalStateException(
                        "TEST_DB_FINGERPRINT_MISSING: fingerprint query returned no row.");
            }
            schema = rs.getString(1);
            serverUuid = rs.getString(2);
            hostname = rs.getString(3);
            serverPort = rs.getInt(4);
        }
        TestDatabaseGuard.requireSchema(schema);
        TestDatabaseGuard.requireServerPort(serverPort);
        TestDatabaseGuard.requireFingerprint(System.getenv("TEST_DB_SERVER_UUID"), serverUuid);
        TestDatabaseGuard.requireHostname(System.getenv("TEST_DB_HOSTNAME"), hostname);
    }

    private static String env(String key, String fallback) {
        String value = System.getenv(key);
        return value == null || value.isBlank() ? fallback : value;
    }
}
