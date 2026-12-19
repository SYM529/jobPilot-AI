package com.jobpilot.ai.credential;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.concurrent.atomic.AtomicInteger;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;

import com.jobpilot.testsupport.TestDatabases;
import com.jobpilot.user.repository.JdbcUserRepository;
import com.jobpilot.user.repository.UserRepository;

/**
 * {@link JdbcAiCredentialRepository} 的真实 MySQL 集成测试（E.24-A）。
 *
 * <p>连接目标由 {@link TestDatabases} 强制（3308 / jobpilot_test / V23）；不可达时整类 SKIPPED。
 * 数据隔离：每个方法独立用户，{@code @AfterEach} 只删本轮凭据与用户行。
 *
 * <p>覆盖：密文落库与掩码、省略新密文时沿用旧密文（指纹/hint/版本不变）、
 * 失败验证标记 invalid、跨用户隔离。
 */
class JdbcAiCredentialRepositoryTest {

    private static final String RUN_ID = DateTimeFormatter.ofPattern("yyyyMMddHHmmss")
            .withZone(ZoneOffset.UTC).format(Instant.now());

    private static final AtomicInteger METHOD_SEQ = new AtomicInteger();

    private static JdbcTemplate jdbc;

    private static UserRepository users;

    private static JdbcAiCredentialRepository repository;

    private static Clock clock;

    private long userId;

    @BeforeAll
    static void setUpClass() {
        if (!TestDatabases.reachable()) {
            return;
        }
        jdbc = new JdbcTemplate(TestDatabases.dataSource());
        users = new JdbcUserRepository(jdbc);
        clock = Clock.fixed(Instant.parse("2026-12-09T12:00:00Z"), ZoneOffset.UTC);
        repository = new JdbcAiCredentialRepository(jdbc, clock);
    }

    @BeforeEach
    void setUp() {
        assumeTrue(TestDatabases.reachable(),
                "NOT_RUN/BLOCKED：需要真实测试库（3308 / jobpilot_test / V23）");
        int methodNo = METHOD_SEQ.incrementAndGet();
        var user = users.insert(
                "cred-" + RUN_ID + "-" + methodNo + "@example.test",
                "CRED TEST " + RUN_ID + " #" + methodNo,
                "cred-test-placeholder-not-a-credential");
        userId = user.id();
    }

    @AfterEach
    void tearDown() {
        if (userId <= 0) {
            return;
        }
        jdbc.update("DELETE FROM user_ai_credentials WHERE user_id = ?", userId);
        jdbc.update("DELETE FROM users WHERE id = ?", userId);
    }

    @Test
    @DisplayName("保存密文并回读掩码（keyHint 不含明文）")
    void saveStoresCiphertextAndHint() {
        UserAiCredential saved = repository.save(draft(
                "https://api.deepseek.com/v1", "deepseek-chat",
                new byte[]{1, 2, 3}, "c1", "fp1", "…abcd"));

        assertThat(saved.keyHint()).isEqualTo("…abcd");
        assertThat(saved.keyVersion()).isEqualTo("c1");
        assertThat(saved.keyFingerprint()).isEqualTo("fp1");
        assertThat(saved.status()).isEqualTo("active");
        assertThat(saved.baseUrl()).isEqualTo("https://api.deepseek.com/v1");
    }

    @Test
    @DisplayName("省略新密文时沿用旧密文（指纹/hint/版本不变，仅改 model/baseUrl）")
    void saveWithoutSecretReusesExisting() {
        UserAiCredential first = repository.save(draft(
                "https://api.deepseek.com/v1", "deepseek-chat",
                new byte[]{9, 8, 7}, "c1", "fp-original", "…old1"));

        UserAiCredential updated = repository.save(new AiCredentialRepository.SecretDraft(
                userId, AiCredentialRepository.PROVIDER_OPENAI_COMPATIBLE,
                "https://api.deepseek.com/v1", "deepseek-reasoner",
                null, null, null, null, null, clock.instant()));

        assertThat(updated.model()).isEqualTo("deepseek-reasoner");
        assertThat(updated.keyFingerprint()).isEqualTo("fp-original");
        assertThat(updated.keyHint()).isEqualTo("…old1");
        assertThat(updated.keyVersion()).isEqualTo("c1");
        assertThat(updated.keyFingerprint()).isEqualTo(first.keyFingerprint());
    }

    @Test
    @DisplayName("失败验证标记 invalid；成功恢复 active")
    void markVerificationTogglesStatus() {
        repository.save(draft("https://api.deepseek.com/v1", "m1",
                new byte[]{1}, "c1", "fp", "…abcd"));

        repository.markVerification(userId, AiCredentialRepository.PROVIDER_OPENAI_COMPATIBLE,
                false, clock.instant());
        assertThat(repository.findByUserIdAndProvider(
                userId, AiCredentialRepository.PROVIDER_OPENAI_COMPATIBLE)
                .orElseThrow().status()).isEqualTo("invalid");

        repository.markVerification(userId, AiCredentialRepository.PROVIDER_OPENAI_COMPATIBLE,
                true, clock.instant());
        assertThat(repository.findByUserIdAndProvider(
                userId, AiCredentialRepository.PROVIDER_OPENAI_COMPATIBLE)
                .orElseThrow().status()).isEqualTo("active");
    }

    @Test
    @DisplayName("租户隔离：跨用户不可读、删除只影响本人")
    void tenantIsolation() {
        repository.save(draft("https://api.deepseek.com/v1", "m1",
                new byte[]{1}, "c1", "fp", "…abcd"));

        assertThat(repository.findByUserIdAndProvider(
                userId + 1_000_000, AiCredentialRepository.PROVIDER_OPENAI_COMPATIBLE)).isEmpty();
        assertThat(repository.delete(
                userId + 1_000_000, AiCredentialRepository.PROVIDER_OPENAI_COMPATIBLE)).isFalse();
        assertThat(repository.findByUserIdAndProvider(
                userId, AiCredentialRepository.PROVIDER_OPENAI_COMPATIBLE)).isPresent();
    }

    private AiCredentialRepository.SecretDraft draft(
            String baseUrl, String model, byte[] ciphertext, String version,
            String fingerprint, String hint) {
        return new AiCredentialRepository.SecretDraft(
                userId, AiCredentialRepository.PROVIDER_OPENAI_COMPATIBLE,
                baseUrl, model, ciphertext, new byte[12], version, fingerprint, hint,
                clock.instant());
    }
}
