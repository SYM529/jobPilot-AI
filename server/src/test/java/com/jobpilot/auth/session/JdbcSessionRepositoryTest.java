package com.jobpilot.auth.session;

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
import com.jobpilot.user.repository.JdbcUserRepository;

/**
 * {@link JdbcSessionRepository} 的<b>真实数据库集成测试</b>（E.2-C2-b）。
 *
 * <p><b>BLOCKED 声明</b>：本阶段禁止连接 MySQL / 启动 Docker（提示词 §五），当前环境必然跳过
 * （surefire Skipped）。DB 可用且已执行 V1/V2 迁移后真实运行。
 *
 * <p>重点验证<b>只有数据库才能给</b>的语义：原子消费的重放语义（第二次 affected=0）、
 * {@code uk_session_hash} 全局唯一、{@code uk_session_version} 代次唯一、撤销的按用户隔离。
 * 10 秒窗口的锁竞争并发（ADR-002 §11 M 系列）仍需 Testcontainers 方案，本类不覆盖。
 */
class JdbcSessionRepositoryTest {

    private static volatile boolean dbAvailable = false;

    private JdbcTemplate jdbc;

    private JdbcUserRepository users;

    private JdbcSessionRepository sessions;

    @BeforeAll
    static void probeDatabase() {
        try (Connection ignored = openConnection()) {
            dbAvailable = true;
        } catch (Exception ex) {
            dbAvailable = false;
        }
    }

    /**
     * 连接目标统一由 {@link TestDatabases} 决定（E.7-F-F-C）：
     * 库名固定 {@code jobpilot_test}，不再读 {@code DB_NAME}——
     * 修复前正是 {@code env("DB_NAME", "jobpilot")} 让本测试写进了业务库。
     */
    private static Connection openConnection() throws Exception {
        return TestDatabases.openConnection();
    }

    @BeforeEach
    void setUp() {
        assumeTrue(dbAvailable,
                "BLOCKED：MySQL 不可达——本用例需要真实数据库（提示词 §四）");
        jdbc = new JdbcTemplate(newDataSource());
        users = new JdbcUserRepository(jdbc);
        sessions = new JdbcSessionRepository(jdbc);
    }

    private static javax.sql.DataSource newDataSource() {
        return TestDatabases.dataSource();
    }

    private long newUser() {
        return users.insert(
                "c2b-it-sess-" + UUID.randomUUID() + "@example.com",
                "会话集成测试",
                "$argon2id$v=19$m=19456,t=2,p=1$itsession$hash").id();
    }

    /**
     * V20 起 user_sessions.family_id 有外键指向 refresh_families：
     * 真实链路（E.22-A-R3e）先 {@code insertFamily} 再 {@code insertInitialSession}，
     * 测试必须遵循同一顺序，否则会撞 fk_session_family。
     */
    private String newFamily(long userId) {
        String family = UUID.randomUUID().toString();
        sessions.insertFamily(userId, family, null);
        return family;
    }

    @Test
    @DisplayName("insertInitialSession → lockByTokenHash 往返：只存哈希、version=0")
    void insertInitial_and_lock_roundtrip() {
        long userId = newUser();
        String token = RefreshTokens.generate();
        String family = newFamily(userId);

        long sessionId = sessions.insertInitialSession(userId, family, RefreshTokens.sha256Hex(token));
        assertThat(sessionId).isPositive();

        UserSession.Locked locked = sessions
                .lockByTokenHash(RefreshTokens.sha256Hex(token))
                .orElseThrow();
        assertThat(locked.session().id()).isEqualTo(sessionId);
        assertThat(locked.session().userId()).isEqualTo(userId);
        assertThat(locked.session().tokenVersion()).isZero();
        assertThat(locked.session().refreshTokenHash())
                .isEqualTo(RefreshTokens.sha256Hex(token))
                .isNotEqualTo(token);
        assertThat(locked.dbNow()).isNotNull();
        assertThat(locked.session().expiresAt()).isAfter(locked.session().issuedAt());
    }

    @Test
    @DisplayName("原子消费的数据库语义：第一次 affected=1，第二次（重放）affected=0")
    void consume_isAtomic_secondUseReturnsZero() {
        long userId = newUser();
        String hash = RefreshTokens.sha256Hex(RefreshTokens.generate());
        sessions.insertInitialSession(userId, newFamily(userId), hash);

        assertThat(sessions.consumeByTokenHash(hash)).isEqualTo(1);
        // 重放同一哈希：revoked_at 已非 NULL，四条件 WHERE 不再命中——这就是重放防护的库级基础
        assertThat(sessions.consumeByTokenHash(hash)).isZero();
    }

    @Test
    @DisplayName("uk_session_hash 全局唯一：同一哈希插入两行被数据库拒绝")
    void duplicateHash_rejectedByUniqueKey() {
        long userId = newUser();
        String hash = RefreshTokens.sha256Hex(RefreshTokens.generate());
        sessions.insertInitialSession(userId, newFamily(userId), hash);

        assertThatThrownBy(() ->
                sessions.insertInitialSession(userId, newFamily(userId), hash))
                .isInstanceOf(DuplicateKeyException.class);
    }

    @Test
    @DisplayName("轮换插入：version+1、rotated_from 指向旧行、expires ≤ family 上限")
    void insertRotation_linksToPreviousRow() {
        long userId = newUser();
        String family = newFamily(userId);
        String firstHash = RefreshTokens.sha256Hex(RefreshTokens.generate());
        long firstId = sessions.insertInitialSession(userId, family, firstHash);
        sessions.consumeByTokenHash(firstHash);

        String secondHash = RefreshTokens.sha256Hex(RefreshTokens.generate());
        long secondId = sessions.insertRotation(userId, family, secondHash, 1, firstId,
                sessions.lockByTokenHash(firstHash).orElseThrow().session().familyExpiresAt());

        UserSession row = sessions.lockByTokenHash(secondHash).orElseThrow().session();
        assertThat(row.tokenVersion()).isEqualTo(1);
        assertThat(row.rotatedFromId()).isEqualTo(firstId);
        assertThat(row.familyId()).isEqualTo(family);
        // E.7-F-D：锁定读必须把 refresh_token_hash 带出来（此前 LOCK_COLUMNS 漏列，
        // 真实结果集上 mapLocked 直接抛 Column 'refresh_token_hash' not found）
        assertThat(row.refreshTokenHash()).isEqualTo(secondHash);
        assertThat(row.expiresAt()).isBeforeOrEqualTo(row.familyExpiresAt());
    }

    @Test
    @DisplayName("refresh_token_hash 逐行映射：同 family 两代各返回自己的哈希，且撤销状态正确（E.7-F-D）")
    void refreshTokenHash_mapsPerRow() {
        long userId = newUser();
        String family = newFamily(userId);
        String firstHash = RefreshTokens.sha256Hex(RefreshTokens.generate());
        long firstId = sessions.insertInitialSession(userId, family, firstHash);
        sessions.consumeByTokenHash(firstHash);

        String secondHash = RefreshTokens.sha256Hex(RefreshTokens.generate());
        sessions.insertRotation(userId, family, secondHash, 1, firstId,
                sessions.lockByTokenHash(firstHash).orElseThrow().session().familyExpiresAt());

        UserSession oldRow = sessions.lockByTokenHash(firstHash).orElseThrow().session();
        UserSession newRow = sessions.lockByTokenHash(secondHash).orElseThrow().session();

        assertThat(oldRow.refreshTokenHash()).isEqualTo(firstHash);
        assertThat(newRow.refreshTokenHash()).isEqualTo(secondHash);
        assertThat(oldRow.refreshTokenHash()).isNotEqualTo(newRow.refreshTokenHash());
        assertThat(oldRow.isRevoked()).isTrue();
        assertThat(newRow.isRevoked()).isFalse();
        assertThat(oldRow.tokenVersion()).isZero();
        assertThat(newRow.tokenVersion()).isEqualTo(1);
    }

    @Test
    @DisplayName("撤销按 userId 隔离：revokeAllForUser 不影响其它用户的任何会话")
    void revokeAllForUser_isolatesUsers() {
        long userA = newUser();
        long userB = newUser();
        String hashA = RefreshTokens.sha256Hex(RefreshTokens.generate());
        String hashB = RefreshTokens.sha256Hex(RefreshTokens.generate());
        sessions.insertInitialSession(userA, newFamily(userA), hashA);
        sessions.insertInitialSession(userB, newFamily(userB), hashB);

        int revoked = sessions.revokeAllForUser(userA, "logout");

        assertThat(revoked).isEqualTo(1);
        assertThat(sessions.lockByTokenHash(hashA).orElseThrow().session().isRevoked()).isTrue();
        assertThat(sessions.lockByTokenHash(hashB).orElseThrow().session().isRevoked()).isFalse();
    }
}
