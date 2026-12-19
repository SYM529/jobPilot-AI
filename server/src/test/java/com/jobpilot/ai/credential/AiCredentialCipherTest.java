package com.jobpilot.ai.credential;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Base64;

import org.junit.jupiter.api.Test;

/**
 * BYOK 加密器（E.24-A P0）：AAD 绑定、KID 轮换、fail-closed。
 */
class AiCredentialCipherTest {

    private static final String K1 = Base64.getEncoder().encodeToString(new byte[32]);
    private static final String K2 = Base64.getEncoder().encodeToString(fill((byte) 7));

    private static byte[] fill(byte value) {
        byte[] raw = new byte[32];
        java.util.Arrays.fill(raw, value);
        return raw;
    }

    private AiCredentialCipher cipher() {
        return AiCredentialCipher.fromSpec("c1", "c1:" + K1 + ",c2:" + K2);
    }

    @Test
    void roundTripRestoresPlaintext() {
        AiCredentialCipher cipher = cipher();
        var encrypted = cipher.encrypt("sk-user-secret", 42L, "openai_compatible");

        assertEquals("c1", encrypted.keyVersion());
        assertEquals(12, encrypted.iv().length);
        assertEquals("sk-user-secret",
                cipher.decrypt(encrypted.iv(), encrypted.ciphertext(), "c1", 42L, "openai_compatible"));
    }

    @Test
    void samePlaintextProducesDifferentCiphertext() {
        AiCredentialCipher cipher = cipher();
        var first = cipher.encrypt("sk-same", 1L, "openai_compatible");
        var second = cipher.encrypt("sk-same", 1L, "openai_compatible");

        assertNotEquals(Base64.getEncoder().encodeToString(first.ciphertext()),
                Base64.getEncoder().encodeToString(second.ciphertext()));
    }

    @Test
    void ciphertextBoundToUser() {
        AiCredentialCipher cipher = cipher();
        var encrypted = cipher.encrypt("sk-alice", 1L, "openai_compatible");

        assertThrows(IllegalStateException.class, () ->
                cipher.decrypt(encrypted.iv(), encrypted.ciphertext(), "c1", 2L, "openai_compatible"));
    }

    @Test
    void ciphertextBoundToProvider() {
        AiCredentialCipher cipher = cipher();
        var encrypted = cipher.encrypt("sk-alice", 1L, "openai_compatible");

        assertThrows(IllegalStateException.class, () ->
                cipher.decrypt(encrypted.iv(), encrypted.ciphertext(), "c1", 1L, "other"));
    }

    @Test
    void oldKidStillDecryptsAfterRotation() {
        AiCredentialCipher cipher = cipher();
        var encrypted = cipher.encrypt("sk-old", 1L, "openai_compatible");

        AiCredentialCipher rotated = AiCredentialCipher.fromSpec("c2", "c1:" + K1 + ",c2:" + K2);
        assertEquals("sk-old",
                rotated.decrypt(encrypted.iv(), encrypted.ciphertext(), "c1", 1L, "openai_compatible"));
    }

    @Test
    void unknownKidFailsClosed() {
        AiCredentialCipher cipher = cipher();
        var encrypted = cipher.encrypt("sk-old", 1L, "openai_compatible");

        AiCredentialCipher withoutOld = AiCredentialCipher.fromSpec("c2", "c2:" + K2);
        assertThrows(IllegalStateException.class, () ->
                withoutOld.decrypt(encrypted.iv(), encrypted.ciphertext(), "c1", 1L, "openai_compatible"));
    }

    @Test
    void tamperedCiphertextFailsClosed() {
        AiCredentialCipher cipher = cipher();
        var encrypted = cipher.encrypt("sk-secret", 1L, "openai_compatible");
        byte[] tampered = encrypted.ciphertext().clone();
        tampered[0] ^= 0x01;

        assertThrows(IllegalStateException.class, () ->
                cipher.decrypt(encrypted.iv(), tampered, "c1", 1L, "openai_compatible"));
    }

    @Test
    void invalidSpecsRejected() {
        assertThrows(IllegalArgumentException.class, () -> AiCredentialCipher.fromSpec("", "c1:" + K1));
        assertThrows(IllegalArgumentException.class, () -> AiCredentialCipher.fromSpec("c1", ""));
        assertThrows(IllegalArgumentException.class, () -> AiCredentialCipher.fromSpec("c1", "c2:" + K1));
        assertThrows(IllegalArgumentException.class,
                () -> AiCredentialCipher.fromSpec("c1", "c1:" + Base64.getEncoder().encodeToString(new byte[16])));
        assertThrows(IllegalArgumentException.class, () -> AiCredentialCipher.fromSpec("c1", "c1:not-base64!!"));
        assertThrows(IllegalArgumentException.class,
                () -> AiCredentialCipher.fromSpec("c1", "c1:" + K1 + ",c1:" + K2));
    }

    @Test
    void toStringDoesNotLeakSecret() {
        AiCredentialCipher cipher = cipher();
        var encrypted = cipher.encrypt("sk-super-secret", 1L, "openai_compatible");
        assertTrue(encrypted.toString().contains("withheld"));
        assertEquals(-1, encrypted.toString().indexOf("sk-super-secret"));
    }
}
