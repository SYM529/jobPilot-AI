package com.jobpilot.match.repository;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.math.BigDecimal;
import java.sql.Connection;
import java.sql.DriverManager;

import javax.sql.DataSource;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.SimpleDriverDataSource;
import org.springframework.jdbc.datasource.init.ScriptUtils;

import com.jobpilot.match.domain.JobMatch;
import com.jobpilot.match.domain.MatchVerdict;
import com.jobpilot.testsupport.TestDatabases;

/**
 * {@code job_matches} 的真实 JDBC 集成测试（E.4-A）。
 *
 * <p><b>状态 BLOCKED</b>：本机没有 MySQL，且本阶段未授权连接数据库。
 * 用例用 {@link org.junit.jupiter.api.Assumptions} 探测连接，不可达即 Skipped——
 * 这是<b>如实标记</b>，不是"通过"。数据库可用时这些用例可直接运行。
 *
 * <p>覆盖：插入回读、五列唯一键冲突、跨用户不可见、按职位过滤、JSON 列原样保存。
 */
class JdbcJobMatchRepositoryTest {

    /**
     * 独立测试库连接串（E.7-F-C 起统一由 {@link TestDatabases} 提供）。
     *
     * <p>库名为编译期常量 {@code jobpilot_test}，不读取 {@code JOBPILOT_TEST_DB_URL}，
     * 也不从 {@code DB_NAME} 取值——这两条路都可能把用例指向主库 {@code jobpilot}。
     */
    private static final String URL = TestDatabases.url();

    private boolean available;

    private JdbcTemplate jdbc;

    private JdbcJobMatchRepository repository;

    /**
     * 夹具装载（E.7-F-D）：本类用固定 id（user 7、job 5/6、resume 1/42、version 11/12）断言，
     * 全新迁移出来的 jobpilot_test 里没有这些父行。夹具脚本幂等，只动 jobpilot_test。
     */
    @BeforeAll
    static void seedFixtures() throws Exception {
        if (!probe()) {
            return; // 数据库不可达：交给 @BeforeEach 的 assumeTrue 记为 Skipped
        }
        try (Connection con = TestDatabases.openConnection()) {
            ScriptUtils.executeSqlScript(
                    con, new ClassPathResource("db/fixtures/jobpilot_test_seed.sql"));
        }
    }

    @BeforeEach
    void setUp() {
        available = probe();
        assumeTrue(available,
                "BLOCKED：MySQL 不可达——本用例需要真实数据库（不得以 Mock 冒充集成测试）");
        jdbc = new JdbcTemplate(dataSource());
        // 【E.7-F-D】测试隔离：多个用例插入同一五列唯一键组合
        // (7, 5, 11, 'rules-mvp-1', 'mvp-1')，共享库上不做清理会互相踩 DuplicateKey。
        // 只清 fixture 用户（7/8）的匹配行，只发生在 jobpilot_test。
        jdbc.update("DELETE FROM job_matches WHERE user_id IN (7, 8)");
        repository = new JdbcJobMatchRepository(jdbc);
    }

    /**
     * 构造数据源（驱动注册可能抛受检异常，这里收敛为运行时异常）。
     *
     * <p>E.19-B0：包装为"取连接即校验实例指纹"，避免自建数据源绕过 {@link TestDatabases} 的安全检查。
     */
    private static DataSource dataSource() {
        try {
            return TestDatabases.verified(new SimpleDriverDataSource(
                    new com.mysql.cj.jdbc.Driver(), URL,
                    TestDatabases.user(),
                    TestDatabases.password()));
        } catch (java.sql.SQLException ex) {
            throw new IllegalStateException("MySQL 驱动初始化失败", ex);
        }
    }

    private static boolean probe() {
        return TestDatabases.reachable();
    }

    @Test
    @DisplayName("插入后回读：分数/结论/JSON 列原样保存")
    void insertAndRead() {
        JobMatch row = repository.insert(new JobMatchRepository.NewMatch(
                7L, 5L, 1L, 11L, new BigDecimal("61.500"), MatchVerdict.PARTIALLY_MATCHED,
                "[{\"dimension\":\"skills\"}]", "{\"reportVersion\":\"e4a-1\"}",
                "[]", "[]", "rules-mvp-1", "mvp-1"));

        JobMatch read = repository.findByIdAndUserId(row.id(), 7L).orElseThrow();
        // BigDecimal：按数值比较（61.500 / 61.5 是同一个分数），同时保留列的三位小数
        assertThat(read.scoreTotal()).isEqualByComparingTo("61.500");
        assertThat(read.scoreTotal().scale()).isEqualTo(3);
        assertThat(read.verdict()).isEqualTo(MatchVerdict.PARTIALLY_MATCHED);
        // 【E.7-F-D】MySQL 的 JSON 列会规范化存储（冒号后补空格），断言语义等价而非字节等价
        assertThat(read.dimScoresJson().replaceAll("\\s+", ""))
                .isEqualTo("[{\"dimension\":\"skills\"}]");
    }
    @Test
    @DisplayName("Q-15：无法计算分数时落库为 NULL，读回仍为 null（不是 0）")
    void nullScoreIsPersistedAsNull() {
        JobMatch row = repository.insert(new JobMatchRepository.NewMatch(
                7L, 5L, 1L, 11L, null, MatchVerdict.INSUFFICIENT_EVIDENCE,
                "[]", "{\"reportVersion\":\"e4b-1\"}", "[]", "[]",
                "rules-mvp-2", "mvp-1"));

        JobMatch read = repository.findByIdAndUserId(row.id(), 7L).orElseThrow();
        assertThat(read.scoreTotal()).isNull();
        assertThat(read.resumeId()).isEqualTo(1L);
        assertThat(read.verdict()).isEqualTo(MatchVerdict.INSUFFICIENT_EVIDENCE);
    }

    @Test
    @DisplayName("FK-1：resume_id 必须真实写入（复合外键依赖它）")
    void resumeIdIsPersisted() {
        // 【E.7-F-D】原用例用"简历 42 + 版本 11"，但 V11 的 fk_matches_resume_version 是
        // (user_id, resume_id, resume_version_id) 三元外键，版本 11 属于简历 1，
        // 因此该组合在 V11 之后不可能成立。改用简历 42 自己的版本 13（夹具中已备）。
        JobMatch row = repository.insert(new JobMatchRepository.NewMatch(
                7L, 5L, 42L, 13L, new BigDecimal("30.000"), MatchVerdict.PARTIALLY_MATCHED, "[]", "{}", "[]", "[]",
                "rules-mvp-2", "mvp-1"));

        assertThat(repository.findByIdAndUserId(row.id(), 7L).orElseThrow().resumeId())
                .isEqualTo(42L);
    }

    @Test
    @DisplayName("五列唯一键：同组合重复插入抛 DuplicateKeyException")
    void uniqueKeyIsEnforced() {
        JobMatchRepository.NewMatch row = new JobMatchRepository.NewMatch(
                7L, 5L, 1L, 11L, new BigDecimal("50.000"), MatchVerdict.MATCHED, "[]", "{}", "[]", "[]",
                "rules-mvp-1", "mvp-1");
        repository.insert(row);

        assertThat(org.assertj.core.api.Assertions.catchThrowable(
                () -> repository.insert(row)))
                .isInstanceOf(org.springframework.dao.DuplicateKeyException.class);
    }

    @Test
    @DisplayName("跨用户不可见：他人 userId 查不到该行")
    void tenantIsolation() {
        JobMatch row = repository.insert(new JobMatchRepository.NewMatch(
                7L, 5L, 1L, 11L, new BigDecimal("50.000"), MatchVerdict.MATCHED, "[]", "{}", "[]", "[]",
                "rules-mvp-1", "mvp-1"));

        assertThat(repository.findByIdAndUserId(row.id(), 8L)).isEmpty();
        assertThat(repository.findByUserId(8L,
                new JobMatchRepository.Query(null, 1, 20)).total()).isZero();
    }

    @Test
    @DisplayName("按职位过滤：只返回该职位的结果")
    void filterByJob() {
        repository.insert(new JobMatchRepository.NewMatch(
                7L, 5L, 1L, 11L, new BigDecimal("50.000"), MatchVerdict.MATCHED, "[]", "{}", "[]", "[]",
                "rules-mvp-1", "mvp-1"));
        repository.insert(new JobMatchRepository.NewMatch(
                7L, 6L, 1L, 12L, new BigDecimal("40.000"), MatchVerdict.PARTIALLY_MATCHED, "[]", "{}", "[]", "[]",
                "rules-mvp-1", "mvp-1"));

        assertThat(repository.findByUserId(7L,
                new JobMatchRepository.Query(5L, 1, 20)).total()).isEqualTo(1);
        assertThat(repository.findByUserId(7L,
                new JobMatchRepository.Query(null, 1, 20)).total()).isEqualTo(2);
    }

    @Test
    @DisplayName("CHECK 约束：非法 verdict 被数据库拒绝")
    void invalidVerdictIsRejected() {
        assertThat(org.assertj.core.api.Assertions.catchThrowable(() -> jdbc.update(
                "INSERT INTO job_matches (user_id, job_id, resume_version_id, score_total, verdict, "
                        + "model_version, weight_config_version, created_at) "
                        + "VALUES (7, 5, 11, 10.0, 'definitely_not_a_verdict', 'm', 'w', NOW())")))
                .isInstanceOf(org.springframework.dao.DataAccessException.class);
    }
}
