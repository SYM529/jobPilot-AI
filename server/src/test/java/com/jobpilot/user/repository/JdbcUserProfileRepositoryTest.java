package com.jobpilot.user.repository;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.sql.Connection;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;

import tools.jackson.databind.json.JsonMapper;

import com.jobpilot.testsupport.TestDatabases;
import com.jobpilot.user.domain.UserProfile;
import com.jobpilot.user.domain.UserProfileDraft;

/**
 * {@link JdbcUserProfileRepository} 的<b>真实数据库集成测试</b>（E.2-C4；E.2-D2 重写为 upsert）。
 *
 * <p><b>BLOCKED 声明</b>：本阶段禁止连接 MySQL（提示词 §九），当前环境必然跳过；
 * DB 可用且已执行 V1 + V3 迁移后真实运行。不以 Mock 冒充集成测试。
 *
 * <p><b>E.2-D2 §五重点——并发首写</b>：生产实现是单条
 * {@code INSERT ... ON DUPLICATE KEY UPDATE}（原子语句，UPDATE 分支仅命中本 userId 行）；
 * 并发测试在<b>真实 MySQL</b> 上由行级锁保证互斥。替身上无法模拟行级锁，
 * 数据库级并发语义只能在这里验证（BLOCKED 如实标注，不以 Mock 冒充）。
 */
class JdbcUserProfileRepositoryTest {

    private static volatile boolean dbAvailable = false;

    private JdbcTemplate jdbc;

    private JdbcUserRepository users;

    private JdbcUserProfileRepository profiles;

    @BeforeAll
    static void probeDatabase() {
        try (Connection ignored = openConnection()) {
            dbAvailable = true;
        } catch (Exception ex) {
            dbAvailable = false;
        }
    }

    /** 连接目标统一由 {@link TestDatabases} 决定：库名固定 jobpilot_test，不读 DB_NAME（E.7-F-F-C）。 */
    private static Connection openConnection() throws Exception {
        return TestDatabases.openConnection();
    }

    @BeforeEach
    void setUp() {
        assumeTrue(dbAvailable,
                "BLOCKED：MySQL 不可达——本用例需要真实数据库 + V3 迁移（提示词 §八.3：不以 Mock 冒充）");
        jdbc = new JdbcTemplate(newDataSource());
        users = new JdbcUserRepository(jdbc);
        profiles = new JdbcUserProfileRepository(jdbc, JsonMapper.builder().build());
    }

    private static javax.sql.DataSource newDataSource() {
        return TestDatabases.dataSource();
    }

    private long newUser() {
        return users.insert(
                "d2-it-prof-" + UUID.randomUUID() + "@example.com",
                "资料集成测试",
                "$argon2id$v=19$m=19456,t=2,p=1$itprofile$hash").id();
    }

    private static UserProfileDraft draftOf(String headline, String summary, String location,
            List<String> roles, List<String> prefs) {
        return new UserProfileDraft(headline, summary, location, roles, prefs);
    }

    // ------------------------------------------------------------------
    // 一、基本 upsert 语义（JDBC 参数绑定 / NULL 映射 / JSON 往返）
    // ------------------------------------------------------------------

    @Test
    @DisplayName("upsert 首次创建 → findByUserId 往返：JSON 列与 NULL 语义正确")
    void upsert_thenFind_roundtrip() {
        long userId = newUser();
        UserProfile saved = profiles.upsert(userId,
                draftOf("后端工程师", "十年经验", "重庆", List.of("Backend", "Platform"), List.of("remote")));

        assertThat(saved.userId()).isEqualTo(userId);
        assertThat(saved.id()).isPositive();
        assertThat(saved.createdAt()).isNotNull();

        UserProfile reloaded = profiles.findByUserId(userId).orElseThrow();
        assertThat(reloaded.headline()).isEqualTo("后端工程师");
        assertThat(reloaded.location()).isEqualTo("重庆");
        assertThat(reloaded.targetRoles()).containsExactly("Backend", "Platform");
        assertThat(reloaded.workplacePrefs()).containsExactly("remote");
    }

    @Test
    @DisplayName("upsert 二次调用 = 内容替换；created_at 不被改写（ODKU UPDATE 分支只列内容列）")
    void upsert_twice_overwritesAndKeepsCreatedAt() {
        long userId = newUser();
        UserProfile first = profiles.upsert(userId,
                draftOf("第一版", null, null, null, null));
        UserProfile second = profiles.upsert(userId,
                draftOf("第二版", "新描述", "成都", List.of("Arch"), null));

        UserProfile reloaded = profiles.findByUserId(userId).orElseThrow();
        assertThat(reloaded.headline()).isEqualTo("第二版");
        assertThat(reloaded.summary()).isEqualTo("新描述");
        assertThat(reloaded.targetRoles()).containsExactly("Arch");
        // PUT 整体替换：第二次未提交的 workplacePrefs 被清空（null/[] 归一，U-7）
        assertThat(reloaded.workplacePrefs()).isNull();
        assertThat(reloaded.createdAt()).isEqualTo(first.createdAt());
        assertThat(reloaded.id()).isEqualTo(first.id());
    }

    @Test
    @DisplayName("空值保真：全 null draft 往返仍是 null（JDBC NULL 绑定，非空串）")
    void upsert_allNulls_roundtripAsNulls() {
        long userId = newUser();
        profiles.upsert(userId, draftOf(null, null, null, null, null));

        UserProfile reloaded = profiles.findByUserId(userId).orElseThrow();
        assertThat(reloaded.headline()).isNull();
        assertThat(reloaded.summary()).isNull();
        assertThat(reloaded.location()).isNull();
        assertThat(reloaded.targetRoles()).isNull();
        assertThat(reloaded.workplacePrefs()).isNull();
    }

    @Test
    @DisplayName("PUT 归一回归：trim / 空数组 → null（防 E.2-B1 发现的问题回归）")
    void putNormalization_noRegression() {
        long userId = newUser();
        profiles.upsert(userId,
                draftOf("  带空白  ", "  描述  ", null, List.of(), List.of("remote")));

        UserProfile reloaded = profiles.findByUserId(userId).orElseThrow();
        assertThat(reloaded.headline()).isEqualTo("带空白");
        assertThat(reloaded.summary()).isEqualTo("描述");
        assertThat(reloaded.location()).isNull();
        assertThat(reloaded.targetRoles()).isNull();          // 空数组 → null
        assertThat(reloaded.workplacePrefs()).containsExactly("remote");
    }

    @Test
    @DisplayName("隔离：user_id 条件绑定——写入/查询都只落在目标 userId 的行")
    void upsert_isolatedPerUser() {
        long owner = newUser();
        long other = newUser();
        profiles.upsert(owner, draftOf("甲的标题", null, null, null, null));
        profiles.upsert(other, draftOf("乙的标题", null, null, null, null));

        assertThat(profiles.findByUserId(owner).orElseThrow().headline()).isEqualTo("甲的标题");
        assertThat(profiles.findByUserId(other).orElseThrow().headline()).isEqualTo("乙的标题");
    }

    // ------------------------------------------------------------------
    // 二、E.2-D2 §五：并发首写（数据库级，替身无法模拟行级锁）
    // ------------------------------------------------------------------

    @Test
    @DisplayName("并发首次建档：N 线程同时对同一 userId upsert → 恰好一行、无 500、最终一致")
    void upsert_concurrentFirstWrite_singleRow() throws Exception {
        long userId = newUser();
        int threads = 8;
        ExecutorService pool = Executors.newFixedThreadPool(threads);
        CountDownLatch start = new CountDownLatch(1);
        AtomicReference<Throwable> failure = new AtomicReference<>();
        try {
            for (int i = 0; i < threads; i++) {
                final int index = i;
                pool.submit(() -> {
                    try {
                        start.await();
                        profiles.upsert(userId,
                                draftOf("并发写入-" + index, null, null, null, null));
                    } catch (Throwable t) {
                        failure.compareAndSet(null, t);
                    }
                });
            }
            start.countDown();
            pool.shutdown();
            assertThat(pool.awaitTermination(20, TimeUnit.SECONDS)).isTrue();
        } finally {
            pool.shutdownNow();
        }

        // 并发首写不得让任何请求以异常失败（ODKU 原子性：无 DuplicateKeyException / 500）
        assertThat(failure.get()).isNull();
        // 恰好一行；id 稳定；内容为其中一个写入者的值（最后提交者胜出，PUT 幂等语义）
        List<UserProfile> rows = jdbc.query(
                "SELECT id, user_id, headline FROM user_profiles WHERE user_id = ?",
                (rs, n) -> new UserProfile(rs.getLong(1), rs.getLong(2), rs.getString(3),
                        null, null, null, null, java.time.Instant.now()),
                userId);
        assertThat(rows).hasSize(1);
        assertThat(rows.get(0).headline()).startsWith("并发写入-");
        assertThat(profiles.findByUserId(userId).orElseThrow().id())
                .isEqualTo(rows.get(0).id());
    }
}
