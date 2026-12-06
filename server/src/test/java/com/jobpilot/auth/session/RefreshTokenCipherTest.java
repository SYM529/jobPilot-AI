package com.jobpilot.auth.session;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.nio.charset.StandardCharsets;
import java.util.Base64;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

class RefreshTokenCipherTest {

    private static final String KEY = Base64.getEncoder().encodeToString(
            "0123456789abcdef0123456789abcdef".getBytes(StandardCharsets.US_ASCII));

    private final RefreshTokenCipher cipher = RefreshTokenCipher.fromSpec("k1", "k1:" + KEY);

    private static final long USER = 7L;
    private static final String FAMILY = "11111111-1111-1111-1111-111111111111";
    private static final String OLD_HASH = "a".repeat(64);
    private static final String KEY_HASH = "b".repeat(64);

    @Test
    @DisplayName("AES-GCM 往返：同一 AAD 解密出原文，KID=activeKid")
    void roundtrip() {
        RefreshTokenCipher.EncryptedSuccessor encrypted = cipher.encrypt(
                "successor-token", USER, FAMILY, OLD_HASH, KEY_HASH);

        assertThat(encrypted.keyVersion()).isEqualTo("k1");
        assertThat(encrypted.iv()).hasSize(12);
        assertThat(cipher.decrypt(
                encrypted.iv(), encrypted.ciphertext(), encrypted.keyVersion(),
                USER, FAMILY, OLD_HASH, KEY_HASH)).isEqualTo("successor-token");
    }

    @Test
    @DisplayName("密文被篡改 → IllegalStateException（500 fail closed）")
    void tamperedCiphertextFailsClosed() {
        RefreshTokenCipher.EncryptedSuccessor encrypted = cipher.encrypt(
                "successor-token", USER, FAMILY, OLD_HASH, KEY_HASH);
        byte[] tampered = encrypted.ciphertext().clone();
        tampered[0] ^= 0x01;

        assertThatThrownBy(() -> cipher.decrypt(
                encrypted.iv(), tampered, encrypted.keyVersion(),
                USER, FAMILY, OLD_HASH, KEY_HASH))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("decrypt failed");
    }

    @Test
    @DisplayName("AAD 不匹配（跨记录搬移）→ 解密失败")
    void aadMismatchFailsClosed() {
        RefreshTokenCipher.EncryptedSuccessor encrypted = cipher.encrypt(
                "successor-token", USER, FAMILY, OLD_HASH, KEY_HASH);

        assertThatThrownBy(() -> cipher.decrypt(
                encrypted.iv(), encrypted.ciphertext(), encrypted.keyVersion(),
                USER, FAMILY, "c".repeat(64), KEY_HASH))
                .isInstanceOf(IllegalStateException.class);
    }

    @Test
    @DisplayName("未知 KID → IllegalStateException（不返回明文）")
    void unknownKidFailsClosed() {
        RefreshTokenCipher.EncryptedSuccessor encrypted = cipher.encrypt(
                "successor-token", USER, FAMILY, OLD_HASH, KEY_HASH);

        assertThatThrownBy(() -> cipher.decrypt(
                encrypted.iv(), encrypted.ciphertext(), "k9",
                USER, FAMILY, OLD_HASH, KEY_HASH))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("unknown kid");
    }

    @Test
    @DisplayName("配置校验：密钥非 32 字节 / activeKid 不在表中 / base64 非法 → IllegalArgumentException")
    void invalidSpecRejected() {
        String shortKey = Base64.getEncoder().encodeToString(new byte[16]);
        assertThatThrownBy(() -> RefreshTokenCipher.fromSpec("k1", "k1:" + shortKey))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> RefreshTokenCipher.fromSpec("k2", "k1:" + KEY))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> RefreshTokenCipher.fromSpec("k1", "k1:not-base64!!"))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> RefreshTokenCipher.fromSpec("k1", "k1:" + KEY + ",k1:" + KEY))
                .isInstanceOf(IllegalArgumentException.class);
    }
}
