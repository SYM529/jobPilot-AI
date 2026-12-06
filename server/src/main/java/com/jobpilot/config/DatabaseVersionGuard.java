package com.jobpilot.config;

import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import javax.sql.DataSource;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.stereotype.Component;

/**
 * 数据库启动门（ADR-003 §3 / §5）。
 *
 * <p>在 Spring 容器就绪后、对外提供业务能力前执行两项硬检查：
 * <ol>
 *   <li>MySQL 版本：{@code SELECT VERSION()} 解析为整数元组，必须满足
 *       {@code major == 8 && minor == 4 && patch >= 13}；</li>
 *   <li>连接池会话时区：{@code SELECT @@session.time_zone} 必须为字面 {@code +00:00}；
 *       {@code SYSTEM} 或任何其他值均判定失败。</li>
 * </ol>
 *
 * <p>任一检查不通过即抛异常，使应用启动失败（fail-fast），
 * 不允许以「版本不符 / 时区漂移」的状态继续提供服务。
 *
 * <p><b>明确禁止</b>：用 {@code startsWith} / {@code compareTo} / 浮点数比较版本号
 * —— {@code 8.10.0} 会被字符串或浮点比较误判为低于 {@code 8.4.0}。
 * 必须使用整数元组比较。
 */
@Component
public class DatabaseVersionGuard implements ApplicationRunner {

    /** 期望主版本号。 */
    public static final int EXPECTED_MAJOR = 8;

    /** 期望次版本号。 */
    public static final int EXPECTED_MINOR = 4;

    /** 最低补丁版本（含）。 */
    public static final int MIN_PATCH = 13;

    /** 期望的连接池会话时区字面值（ADR-003 §5：不允许 SYSTEM）。 */
    public static final String EXPECTED_SESSION_TIME_ZONE = "+00:00";

    /** 版本号前缀解析：允许 {@code 8.4.13-log} 这类后缀。 */
    private static final Pattern VERSION_PREFIX = Pattern.compile("^(\\d+)\\.(\\d+)\\.(\\d+)");

    private static final Logger log = LoggerFactory.getLogger(DatabaseVersionGuard.class);

    private final DataSource dataSource;

    public DatabaseVersionGuard(DataSource dataSource) {
        this.dataSource = dataSource;
    }

    @Override
    public void run(ApplicationArguments args) {
        try (Connection connection = dataSource.getConnection()) {
            String rawVersion = querySingleString(connection, "SELECT VERSION()");
            int[] version = parseAndValidateVersion(rawVersion);

            String sessionTimeZone = querySingleString(connection, "SELECT @@session.time_zone");
            assertSessionTimeZone(sessionTimeZone);

            log.info(
                    "Database guard passed: MySQL version={} (parsed {}.{}.{}), pool session time_zone={}",
                    rawVersion, version[0], version[1], version[2], sessionTimeZone);
        } catch (SQLException e) {
            throw new IllegalStateException("数据库启动检查失败：无法获取连接或执行查询", e);
        }
    }

    /**
     * 纯函数：解析并校验 MySQL 版本字符串。
     *
     * @param rawVersion {@code SELECT VERSION()} 原始返回值，如 {@code "8.4.13"}、{@code "8.4.13-log"}
     * @return 解析结果 {@code [major, minor, patch]}
     * @throws IllegalArgumentException 版本字符串为 null / 空白 / 无法解析
     * @throws IllegalStateException    版本不满足 {@code major==8 && minor==4 && patch>=13}
     */
    public static int[] parseAndValidateVersion(String rawVersion) {
        if (rawVersion == null || rawVersion.isBlank()) {
            throw new IllegalArgumentException("MySQL 版本字符串为空，无法校验");
        }
        Matcher matcher = VERSION_PREFIX.matcher(rawVersion.trim());
        if (!matcher.find()) {
            throw new IllegalArgumentException("无法解析 MySQL 版本字符串: " + rawVersion);
        }
        int major = Integer.parseInt(matcher.group(1));
        int minor = Integer.parseInt(matcher.group(2));
        int patch = Integer.parseInt(matcher.group(3));
        if (major != EXPECTED_MAJOR || minor != EXPECTED_MINOR || patch < MIN_PATCH) {
            throw new IllegalStateException(String.format(
                    "MySQL 版本不符合要求：要求 %d.%d.%d 及以上（同主次版本），实际为 %s",
                    EXPECTED_MAJOR, EXPECTED_MINOR, MIN_PATCH, rawVersion));
        }
        return new int[] {major, minor, patch};
    }

    /**
     * 纯函数：校验连接池会话时区。
     *
     * @param sessionTimeZone {@code SELECT @@session.time_zone} 返回值
     * @throws IllegalStateException 为 {@code null}、{@code SYSTEM} 或非 {@code +00:00}
     */
    public static void assertSessionTimeZone(String sessionTimeZone) {
        if (sessionTimeZone == null) {
            throw new IllegalStateException("连接池会话时区为 NULL，不能作为 UTC 基准");
        }
        String actual = sessionTimeZone.trim();
        if (!EXPECTED_SESSION_TIME_ZONE.equals(actual)) {
            throw new IllegalStateException(String.format(
                    "连接池会话时区必须为字面 %s（不允许 SYSTEM 或其他时区），实际为 %s",
                    EXPECTED_SESSION_TIME_ZONE, actual));
        }
    }

    private static String querySingleString(Connection connection, String sql) throws SQLException {
        try (Statement statement = connection.createStatement();
                ResultSet resultSet = statement.executeQuery(sql)) {
            if (!resultSet.next()) {
                throw new SQLException("查询未返回结果: " + sql);
            }
            return resultSet.getString(1);
        }
    }
}
