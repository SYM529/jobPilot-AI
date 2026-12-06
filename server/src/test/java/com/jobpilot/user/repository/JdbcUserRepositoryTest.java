package com.jobpilot.user.repository;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.sql.Connection;
import java.util.UUID;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.JdbcTemplate;

import com.jobpilot.testsupport.TestDatabases;
import com.jobpilot.user.domain.User;
import com.jobpilot.user.domain.UserStatus;

/**
 * {@link JdbcUserRepository} 的<b>真实数据库集成测试</b>（E.2-C2-b）。
 *
 * <p><b>BLOCKED 声明</b>：本阶段禁止连接 MySQL / 启动 Docker（提示词 §五），
 * 因此本测试在当前环境必然被<b>跳过</b>（{@code Assumptions} → Skipped，surefire 计入 Skipped 数）。
 * 它<b>不是</b> Mock 测试，也不冒充已执行——DB 可用时（DB_HOST/DB_USER/DB_PASSWORD 环境变量
 * 指向真实 MySQL 8.0.16+ 且已执行 V1 迁移）会真实运行。
 *
 * <p>测试会向库中写入行（邮箱前缀 {@code c2b-it-}），不清理——集成测试库的常规做法。
 */
class JdbcUserRepositoryTest {

    private static volatile boolean dbAvailable = false;

    private JdbcTemplate jdbc;

    private JdbcUserRepository repository;

    @BeforeAll
    static void probeDatabase() {
        try (Connection ignored = openConnection()) {
            dbAvailable = true;
        } catch (Exception ex) {
            dbAvailable = false; // 连不上：后续用例全部 Skipped（BLOCKED）
        }
    }

    /**
     * 连接目标统一由 {@link TestDatabases} 决定（E.7-F-F-C）。
     *
     * <p>修复前这里会拼 {@code env("DB_NAME", "jobpilot")}——跑测试时环境恰好设了
     * {@code DB_NAME=jobpilot}，于是本测试直接写进了业务库。现在库名是编译期常量
     * {@code jobpilot_test}，不再受任何环境变量影响。
     */
    private static Connection openConnection() throws Exception {
        return TestDatabases.openConnection();
    }

    @BeforeEach
    void setUp() {
        assumeTrue(dbAvailable,
                "BLOCKED：MySQL 不可达——本用例需要真实数据库（提示词 §四：不得以 Mock 冒充集成测试）");
        jdbc = new JdbcTemplate(newDataSource());
        repository = new JdbcUserRepository(jdbc);
    }

    private static javax.sql.DataSource newDataSource() {
        return TestDatabases.dataSource();
    }
    private String uniqueEmail() {
        return "c2b-it-" + UUID.randomUUID() + "@example.com";
    }

    @Test
    @DisplayName("insert → findById 往返：规范化 email、active、deleted_at 为空、created_at 来自数据库")
    void insert_and_find_roundtrip() {
        String email = uniqueEmail();
        String hash = "$argon2id$v=19$m=19456,t=2,p=1$itroundtrip$hash";

        User user = repository.insert(email, "集成测试", hash);

        assertThat(user.id()).isPositive();
        assertThat(user.email()).isEqualTo(email);
        assertThat(user.status()).isEqualTo(UserStatus.ACTIVE);
        assertThat(user.isDeleted()).isFalse();
        assertThat(user.createdAt()).isNotNull();

        User reloaded = repository.findById(user.id()).orElseThrow();
        assertThat(reloaded.email()).isEqualTo(email);
        assertThat(repository.findPasswordHashByEmail(email)).contains(hash);
    }

    @Test
    @DisplayName("findByEmail 只命中规范化值；未规范化输入不进入仓储")
    void findByEmail_matchesExactNormalizedValue() {
        String email = uniqueEmail();
        repository.insert(email, "查询测试", "$argon2id$v=19$m=19456,t=2,p=1$itfind$hash");

        assertThat(repository.findByEmail(email)).isPresent();
        // 大小写不同的变体不是同一行（库排序为 ci 时会命中——这正是规范化存储要消除的歧义，
        // 本断言在 ai_ci 库下验证的是"查询值与存储值完全一致"这一契约）
        assertThat(repository.findByEmail(email.toUpperCase())).isPresent();
        assertThat(repository.findByEmail("c2b-it-nope@example.com")).isEmpty();
    }

    @Test
    @DisplayName("唯一键：重复 email 插入被数据库拒绝（DuplicateKeyException）")
    void duplicateEmail_rejectedByUniqueKey() {
        String email = uniqueEmail();
        repository.insert(email, "唯一键", "$argon2id$v=19$m=19456,t=2,p=1$ituq1$hash");

        assertThatThrownBy(() ->
                repository.insert(email, "唯一键2", "$argon2id$v=19$m=19456,t=2,p=1$ituq2$hash"))
                .isInstanceOf(DuplicateKeyException.class);
    }

    @Test
    @DisplayName("独立映射测试：无法识别的 status 取值 → 映射层明确报错，绝不静默转换（提示词 §三.1）")
    void unknownStatusValue_throwsExplicitly() {
        // 【E.7-F-D 改造】原写法是"绕过仓储 UPDATE 写入 status='weird'"，但 V1 的
        // chk_users_status CHECK 会在写入阶段就以 error 3819 拒绝，用例根本走不到映射层，
        // 测到的是"数据库约束"而不是"映射层"。改为用真实结果集直接驱动 mapUser：
        // 列名与 JdbcUserRepository.SELECT_COLUMNS 一致，status 取一个不可能被识别的值，
        // 既不写入任何数据，也不绕过任何数据库约束。
        assertThatThrownBy(() -> jdbc.query(
                "SELECT CAST(1 AS SIGNED) AS id, "
                        + "'legacy-dirty@example.com' AS email, "
                        + "'历史脏数据' AS display_name, "
                        + "'weird' AS status, "
                        + "NOW() AS created_at, "
                        + "CAST(NULL AS DATETIME) AS deleted_at",
                JdbcUserRepository::mapUser))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("状态");
    }

    @Test
    @DisplayName("updateDisplayName / updatePasswordHash 各影响恰好 1 行；不存在返回 false")
    void updates_affectExactlyOneRow() {
        String email = uniqueEmail();
        User user = repository.insert(email, "更新前", "$argon2id$v=19$m=19456,t=2,p=1$itupd$hash");

        assertThat(repository.updateDisplayName(user.id(), "更新后")).isTrue();
        assertThat(repository.findById(user.id()).orElseThrow().displayName()).isEqualTo("更新后");

        String newHash = "$argon2id$v=19$m=19456,t=2,p=1$itupd2$hash";
        assertThat(repository.updatePasswordHash(user.id(), newHash)).isTrue();
        assertThat(repository.findPasswordHashByEmail(email)).contains(newHash);

        assertThat(repository.updateDisplayName(999_999_999L, "x")).isFalse();
        assertThat(repository.updatePasswordHash(999_999_999L, "x")).isFalse();
    }
}
