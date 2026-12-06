package com.jobpilot.testsupport;

import java.sql.Connection;
import java.sql.SQLException;

import javax.sql.DataSource;

import org.springframework.jdbc.datasource.DelegatingDataSource;

/**
 * 在<b>每次取连接</b>时保证实例指纹已校验的数据源包装（E.19-B0）。
 *
 * <p>为什么必须包装而不是在测试类里各写一遍 {@code verify()}：
 * 指纹校验的要求是"发生在<b>任何测试数据写入之前</b>"。测试类拿到 {@link DataSource}
 * 之后可能立刻执行 {@code DELETE}/{@code INSERT}（多个 JDBC 测试的 {@code @BeforeEach}
 * 就是清理语句），人工记得"先校验"是不可靠的。包装到 {@code getConnection()} 上，
 * 使"校验"与"拿到可写连接"成为同一个动作。
 *
 * <p>代价控制：校验结果按 JVM 缓存（{@link #verified}），只有首个连接会查询
 * {@code @@server_uuid} / {@code @@hostname} / {@code DATABASE()} / {@code @@port}，
 * 后续连接直接放行，不引入每条连接一次的额外往返。
 *
 * <p>失败语义：校验不通过时<b>关闭连接并抛出</b>，绝不"降级继续"。
 */
final class VerifiedTestDataSource extends DelegatingDataSource {

    /** 本 JVM 内是否已完成一次成功的指纹校验。 */
    private static final Object LOCK = new Object();

    private static boolean verified;

    VerifiedTestDataSource(DataSource target) {
        super(target);
    }

    @Override
    public Connection getConnection() throws SQLException {
        return verify(super.getConnection());
    }

    @Override
    public Connection getConnection(String username, String password) throws SQLException {
        return verify(super.getConnection(username, password));
    }

    /** 供测试观察：本 JVM 是否已校验过（不改变状态）。 */
    static boolean isVerified() {
        synchronized (LOCK) {
            return verified;
        }
    }

    /** 仅供单元测试复位；生产路径不会调用。 */
    static void resetVerifiedForTests() {
        synchronized (LOCK) {
            verified = false;
        }
    }

    private static Connection verify(Connection connection) throws SQLException {
        synchronized (LOCK) {
            if (verified) {
                return connection;
            }
            try {
                TestDatabases.verifyTarget(connection);
                verified = true;
                return connection;
            } catch (RuntimeException | SQLException ex) {
                closeQuietly(connection);
                throw ex;
            }
        }
    }

    private static void closeQuietly(Connection connection) {
        try {
            connection.close();
        } catch (SQLException ignored) {
            // 关闭失败不掩盖原始校验异常
        }
    }
}
