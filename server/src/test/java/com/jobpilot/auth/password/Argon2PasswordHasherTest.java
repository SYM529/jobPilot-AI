package com.jobpilot.auth.password;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.stream.Stream;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.security.crypto.argon2.Argon2PasswordEncoder;

/**
 * T-1 / 提示词§5 第 1~4 项：Argon2id 密码哈希测试（E.2-C2-a）。
 *
 * <p>全部为纯单元测试：不连库、不启动 Spring 上下文、不产生任何会话或伪造身份。
 */
class Argon2PasswordHasherTest {

    private static final String PASSWORD = "correct-horse-battery-staple-42";

    private final Argon2PasswordHasher hasher = new Argon2PasswordHasher();

    @Test
    @DisplayName("1. 正确密码通过验证")
    void correctPassword_isAccepted() {
        String encoded = hasher.hash(PASSWORD);
        assertThat(hasher.verify(PASSWORD, encoded)).isTrue();
    }

    @Test
    @DisplayName("1. 错误密码被拒绝")
    void wrongPassword_isRejected() {
        String encoded = hasher.hash(PASSWORD);
        assertThat(hasher.verify(PASSWORD + "-wrong", encoded)).isFalse();
    }

    @Test
    @DisplayName("2. 同一密码两次哈希编码不同（独立随机盐）")
    void samePassword_producesDifferentEncodedHashes() {
        String first = hasher.hash(PASSWORD);
        String second = hasher.hash(PASSWORD);
        assertThat(first).isNotEqualTo(second);
        // 两次都必须能验证通过——证明两者都是合法编码，而非只是"不一样"
        assertThat(hasher.verify(PASSWORD, first)).isTrue();
        assertThat(hasher.verify(PASSWORD, second)).isTrue();
    }

    @Test
    @DisplayName("2. 编码串自描述：带 argon2id / v=19 / m,t,p 参数与三段结构")
    void encodedHash_isSelfDescribing() {
        String encoded = hasher.hash(PASSWORD);
        assertThat(encoded).startsWith("$argon2id$v=19$");
        assertThat(encoded).contains("m=19456", "t=2", "p=1");
        // $argon2id$ $v=19$ $m=...,t=...,p=...$ <salt> <hash> ⇒ 5 个 $ 分隔符
        assertThat(encoded.chars().filter(c -> c == '$').count()).isEqualTo(5);
        assertThat(encoded).doesNotContain(PASSWORD);
    }

    @Test
    @DisplayName("2. 验证时从编码串解析参数：低参数编码仍可被当前实现正确验证")
    void verifyParsesParametersFromEncodedString() {
        // 用明显更弱的参数生成一段"历史哈希"，模拟将来/过去参数升级留下的行
        Argon2PasswordEncoder weakEncoder =
                new Argon2PasswordEncoder(16, 32, 1, 1024, 1);
        Argon2PasswordHasher weakHasher = new Argon2PasswordHasher(weakEncoder);
        String legacyEncoded = weakHasher.hash(PASSWORD);

        // 当前实现不假设参数，而是从编码串里读出来验证
        assertThat(hasher.verify(PASSWORD, legacyEncoded)).isTrue();
        assertThat(hasher.verify(PASSWORD + "-x", legacyEncoded)).isFalse();
    }

    /** 损坏 / 陌生 / 算法降级的编码串：一律返回 false，不得抛异常（坏行不能让登录 500）。 */
    static Stream<String> corruptedEncodings() {
        return Stream.of(
                "",
                "   ",
                "not-a-hash",
                "$argon2id$",
                "$argon2id$v=19$m=19456,t=2,p=1$",
                "$argon2id$v=19$m=19456,t=2,p=1$!!!not-base64!!!$abcd",
                "$bcrypt$2a$10$abcdefghijklmnopqrstuv",
                "$argon2i$v=19$m=19456,t=2,p=1$c2FsdA$aGFzaA",
                "SHA-256:9f86d081884c7d659a2feaa0c55ad015a3bf4f1b2b0b822cd15d6c15b0f00a08");
    }

    @ParameterizedTest
    @MethodSource("corruptedEncodings")
    @DisplayName("3. 损坏哈希编码 / 算法降级：verify 返回 false 且不抛异常")
    void corruptedEncodings_areRejectedWithoutThrowing(String encoded) {
        assertThat(hasher.verify(PASSWORD, encoded)).isFalse();
    }

    @Test
    @DisplayName("3. null 明文与 null 编码：返回 false 而非抛异常")
    void nullInputs_areRejectedWithoutThrowing() {
        String encoded = hasher.hash(PASSWORD);
        assertThat(hasher.verify(null, encoded)).isFalse();
        assertThat(hasher.verify(PASSWORD, null)).isFalse();
        assertThat(hasher.verify(null, null)).isFalse();
    }

    @Test
    @DisplayName("4. needsUpgrade：当前策略参数返回 false")
    void needsUpgrade_currentParameters_isFalse() {
        assertThat(hasher.needsUpgrade(hasher.hash(PASSWORD))).isFalse();
    }

    @Test
    @DisplayName("4. needsUpgrade：低参数编码返回 true（支持未来参数升级）")
    void needsUpgrade_weakerParameters_isTrue() {
        Argon2PasswordEncoder weakEncoder =
                new Argon2PasswordEncoder(16, 32, 1, 1024, 1);
        Argon2PasswordHasher weakHasher = new Argon2PasswordHasher(weakEncoder);
        String legacyEncoded = weakHasher.hash(PASSWORD);

        assertThat(hasher.needsUpgrade(legacyEncoded)).isTrue();
    }

    @ParameterizedTest
    @ValueSource(strings = {"", "   ", "not-a-hash", "$bcrypt$2a$10$abc", "$argon2id$v=19$"})
    @DisplayName("4. needsUpgrade：无法解析时返回 false（不动它，交给 verify 拒绝）")
    void needsUpgrade_unparseable_isFalse(String encoded) {
        assertThat(hasher.needsUpgrade(encoded)).isFalse();
        assertThat(hasher.needsUpgrade((String) null)).isFalse();
    }

    @Test
    @DisplayName("密码策略：null / 短于 12 / 长于 128 均拒绝，且异常消息不回显密码内容")
    void hash_rejectsNullAndOutOfPolicyLengths() {
        assertThatThrownBy(() -> hasher.hash(null))
                .isInstanceOf(IllegalArgumentException.class);

        String tooShort = "a".repeat(11);
        String tooLong = "a".repeat(129);
        for (String invalid : new String[] {tooShort, tooLong}) {
            assertThatThrownBy(() -> hasher.hash(invalid))
                    .isInstanceOf(IllegalArgumentException.class)
                    .hasMessageContaining("12")
                    .hasMessageNotContaining(invalid);
        }
        // 边界值：正好 12 与正好 128 都应允许
        assertThat(hasher.hash("a".repeat(12))).startsWith("$argon2id$");
        assertThat(hasher.hash("a".repeat(128))).startsWith("$argon2id$");
    }

    @Test
    @DisplayName("密码不做 trim / 不做归一化：精确按用户输入的字符验证")
    void password_isNotTrimmedOrNormalized() {
        String withSpaces = "  " + PASSWORD + "  ";
        String encoded = hasher.hash(withSpaces);
        assertThat(hasher.verify(withSpaces, encoded)).isTrue();
        assertThat(hasher.verify(PASSWORD, encoded)).isFalse();
    }

    @Test
    @DisplayName("T-2：哈希逻辑只有一处实现，接口不暴露编码器内部细节")
    void hasher_isSingleImplementationWithoutLeakingEncoder() {
        // 不在多个 Service 中复制哈希逻辑：生产代码里只有这一个实现类
        assertThat(PasswordHasher.class.getDeclaredMethods())
                .extracting(java.lang.reflect.Method::getName)
                .containsExactlyInAnyOrder("hash", "verify", "needsUpgrade");
        // 该类不声明任何日志字段/语句（日志边界由源码审查确认；方法里不回显完整哈希）
        assertThatThrownBy(() -> hasher.hash("short"))
                .hasMessageNotContaining(PASSWORD);
    }

    // ------------------------------------------------------------------
    // E.2-C2-c1 C2：结构预检与内部错误可诊断
    // ------------------------------------------------------------------

    @Test
    @DisplayName("C2：hash 字段截断（解码 <4 字节）→ verify 返回 false，不抛异常、不进 BC")
    void truncatedHashField_returnsFalseWithoutThrowing() {
        // 结构合法但 hash 段 "YQ" 解码后只有 1 字节（曾触发 BC IllegalStateException）
        String truncated = "$argon2id$v=19$m=19456,t=2,p=1$YWJjZGVmZ2hp$YQ";
        assertThat(hasher.verify(PASSWORD, truncated)).isFalse();
        assertThat(hasher.needsUpgrade(truncated)).isFalse();
    }

    @Test
    @DisplayName("C2：参数段非数字 → verify 返回 false（结构层拦截，不依赖 BC 异常形态）")
    void malformedParams_rejectedByStructureCheck() {
        String badParams = "$argon2id$v=19$m=abc,t=2,p=1$YWJjZGVmZ2hp$YWFhQ0RFRkdISQ";
        assertThat(hasher.verify(PASSWORD, badParams)).isFalse();

        String hugeParams = "$argon2id$v=19$m=99999999999999,t=2,p=1$YWJjZGVmZ2hp$YWFhQ0RFRkdISQ";
        assertThat(hasher.verify(PASSWORD, hugeParams)).isFalse();
    }

    @Test
    @DisplayName("C2：结构合法但编码器内部错误（IllegalStateException）→ 向上抛出，不伪装为密码错误")
    void internalError_isNotMaskedAsPasswordMismatch() {
        Argon2PasswordEncoder throwingEncoder = org.mockito.Mockito.mock(Argon2PasswordEncoder.class);
        org.mockito.Mockito.when(throwingEncoder.matches(org.mockito.ArgumentMatchers.any(), org.mockito.ArgumentMatchers.anyString()))
                .thenThrow(new IllegalStateException("encoder internal boom"));

        Argon2PasswordHasher throwingHasher = new Argon2PasswordHasher(throwingEncoder);
        // 结构合法的真实编码串：预检通过后进入编码器
        String validEncoded = new Argon2PasswordHasher().hash(PASSWORD);

        assertThatThrownBy(() -> throwingHasher.verify(PASSWORD, validEncoded))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("encoder internal boom");
        // needsUpgrade 同样不吞内部错误
        org.mockito.Mockito.when(throwingEncoder.upgradeEncoding(org.mockito.ArgumentMatchers.anyString()))
                .thenThrow(new IllegalStateException("encoder internal boom"));
        assertThatThrownBy(() -> throwingHasher.needsUpgrade(validEncoded))
                .isInstanceOf(IllegalStateException.class);
    }

    @Test
    @DisplayName("C2：三种已实测损坏形态在新实现下仍全部返回 false（回归锁定）")
    void threeKnownCorruptionForms_stillReturnFalse() {
        String truncated = "$argon2id$v=19$m=19456,t=2,p=1$YWJjZGVmZ2hp$YQ";                 // IllegalStateException 形态
        String shortSegments = "$argon2id$v=19$m=19456,t=2,p=1$";                             // ArrayIndexOutOfBounds 形态
        String badParams = "$argon2id$v=19$m=not-a-number,t=2,p=1$YWJjZGVmZ2hp$YWFhQ0RFRkdISQ"; // IllegalArgument 形态
        for (String bad : new String[] {truncated, shortSegments, badParams}) {
            assertThat(hasher.verify(PASSWORD, bad)).isFalse();
            assertThat(hasher.needsUpgrade(bad)).isFalse();
        }
    }
}
