package com.jobpilot.auth.token;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import com.jobpilot.auth.AuthTestFixtures;

/**
 * T-4 / C1 计划 T-4 的 5 条：JWT 密钥注册表（E.2-C2-a）。
 *
 * <p>重点：<b>启动期 fail-closed</b>——配置不合法时构造即抛异常，绝不带病运行。
 */
class JwtKeyRegistryTest {

    private static Map<String, String> keys(String kid, byte[] secret) {
        Map<String, String> map = new LinkedHashMap<>();
        map.put(kid, AuthTestFixtures.b64(secret));
        return map;
    }

    @Test
    @DisplayName("1. 正常配置：primary 可签发、可导出 32 字节 HmacSHA256 密钥")
    void validRegistry_exposesPrimary() {
        JwtKeyRegistry registry = AuthTestFixtures.registry();
        assertThat(registry.primaryKid()).isEqualTo(AuthTestFixtures.PRIMARY_KID);
        assertThat(registry.primaryKey()).isNotNull();
        assertThat(registry.primaryKey().getAlgorithm()).isEqualTo("HmacSHA256");
        assertThat(registry.primaryKey().getEncoded()).hasSize(32);
        assertThat(registry.knownKids())
                .containsExactlyInAnyOrder(AuthTestFixtures.PRIMARY_KID, AuthTestFixtures.OLD_KID);
    }

    @Test
    @DisplayName("2. 旧 kid 仍可验签（轮换期新旧并存）")
    void oldKid_isStillVerifiable() {
        JwtKeyRegistry registry = AuthTestFixtures.registry();
        assertThat(registry.keyFor(AuthTestFixtures.OLD_KID)).isNotNull();
        assertThat(registry.keyFor(AuthTestFixtures.OLD_KID).getEncoded())
                .isEqualTo(AuthTestFixtures.oldSecret());
    }

    @Test
    @DisplayName("3. 未知 kid / null kid：返回 null，不回落默认密钥")
    void unknownKid_returnsNull() {
        JwtKeyRegistry registry = AuthTestFixtures.registry();
        assertThat(registry.keyFor("zzz")).isNull();
        assertThat(registry.keyFor(null)).isNull();
        assertThat(registry.keyFor("")).isNull();
    }

    @Test
    @DisplayName("3. kid 集合只读，不允许运行时注入新密钥")
    void knownKids_isUnmodifiable() {
        JwtKeyRegistry registry = AuthTestFixtures.registry();
        assertThatThrownBy(() -> registry.knownKids().add("evil"))
                .isInstanceOf(UnsupportedOperationException.class);
    }

    @Test
    @DisplayName("4. 密钥不足 32 字节：构造期拒绝（fail-closed）")
    void shortSecret_isRejectedAtConstruction() {
        assertThatThrownBy(() -> new JwtKeyRegistry(
                "k1", keys("k1", AuthTestFixtures.secret(31, 0x11))))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("长度不足 32");
    }

    @Test
    @DisplayName("5. 缺配置：primary-kid 为空 / 密钥表为空 / null 一律拒绝")
    void missingConfig_isRejectedAtConstruction() {
        Map<String, String> valid = keys("k1", AuthTestFixtures.primarySecret());
        assertThatThrownBy(() -> new JwtKeyRegistry(null, valid))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new JwtKeyRegistry("  ", valid))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new JwtKeyRegistry("k1", Collections.emptyMap()))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new JwtKeyRegistry("k1", null))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    @DisplayName("5. primary-kid 存在但不在密钥表中：拒绝启动")
    void primaryKidNotInKeys_isRejected() {
        assertThatThrownBy(() -> new JwtKeyRegistry(
                "missing", keys("k1", AuthTestFixtures.primarySecret())))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("不在密钥表中");
    }

    @Test
    @DisplayName("5. base64 非法 / 密钥为空：拒绝启动，不静默补齐")
    void illegalBase64OrBlank_isRejected() {
        Map<String, String> illegal = new LinkedHashMap<>();
        illegal.put("k1", "not-valid-base64!!!");
        assertThatThrownBy(() -> new JwtKeyRegistry("k1", illegal))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("Base64");

        Map<String, String> blank = new LinkedHashMap<>();
        blank.put("k1", "   ");
        assertThatThrownBy(() -> new JwtKeyRegistry("k1", blank))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    @DisplayName("5. kid 形态非法（含分隔符 / 超长）：拒绝")
    void illegalKid_isRejected() {
        assertThatThrownBy(() -> new JwtKeyRegistry(
                "k/1", keys("k/1", AuthTestFixtures.primarySecret())))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new JwtKeyRegistry(
                "a".repeat(33), keys("a".repeat(33), AuthTestFixtures.primarySecret())))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    @DisplayName("补充：fingerprint 与 toString 不泄露密钥内容")
    void fingerprintAndToString_doNotLeakSecret() {
        JwtKeyRegistry registry = AuthTestFixtures.registry();
        String secretB64 = AuthTestFixtures.b64(AuthTestFixtures.primarySecret());

        String fingerprint = registry.fingerprint(AuthTestFixtures.PRIMARY_KID);
        assertThat(fingerprint).hasSize(8).isNotEqualTo(secretB64);
        assertThat(registry.fingerprint("zzz")).isEqualTo("-");
        assertThat(registry.toString()).doesNotContain(secretB64);
        assertThat(registry.toString()).contains("primary=k1");
    }
}
