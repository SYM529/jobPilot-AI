package com.jobpilot.auth.token;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Duration;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.stream.Stream;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;

import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.JWSObject;

import com.jobpilot.auth.AuthTestFixtures;

/**
 * T-3 / 提示词§5 第 5~10 项 / C1 测试矩阵 A 组 13 条（E.2-C2-a）。
 *
 * <p>全部为 {@code pure} 纯单元测试：固定时钟、固定测试密钥、零数据库、零 Spring 上下文。
 * 所有恶意/畸形令牌都由 {@link AuthTestFixtures} 构造为<b>输入</b>，
 * 生产 {@code JwtCodec} 仍只用 Nimbus 解析。
 */
class JwtCodecTest {

    private static final long USER_ID = 42L;

    private final JwtCodec codec = AuthTestFixtures.codec();

    // ------------------------------------------------------------------
    // A 组：13 条
    // ------------------------------------------------------------------

    @Test
    @DisplayName("A-01 合法令牌：通过，userId = sub")
    void a01_validToken_resolvesUserId() throws Exception {
        String token = codec.issue(USER_ID);
        assertThat(codec.verify(token)).isEqualTo(USER_ID);
    }

    @Test
    @DisplayName("A-01 载荷只含白名单 6 项，不含密码/refresh/PII")
    void a01_payloadContainsOnlyAllowedClaims() throws Exception {
        Map<String, Object> payload = JWSObject.parse(codec.issue(USER_ID))
                .getPayload().toJSONObject();
        assertThat(payload).containsOnlyKeys("iss", "aud", "sub", "iat", "exp", "jti");
        assertThat(payload.toString())
                .doesNotContain("password", "refresh", "email", "status", "secret");
    }

    @ParameterizedTest
    @ValueSource(strings = {"none", "None", "NONE"})
    @DisplayName("A-02 alg:none 一律拒绝（不读取 alg 决定算法）")
    void a02_algNone_isRejected(String alg) {
        String token = AuthTestFixtures.unsecuredToken(alg, AuthTestFixtures.validClaims(USER_ID));
        assertThatThrownBy(() -> codec.verify(token))
                .isInstanceOf(InvalidTokenException.class);
        // 两段式（无签名段）同样拒绝
        String[] parts = token.split("\\.", -1);
        assertThatThrownBy(() -> codec.verify(parts[0] + "." + parts[1]))
                .isInstanceOf(InvalidTokenException.class);
    }

    @Test
    @DisplayName("A-03 算法混淆：header 改成 HS512 并用对应密钥签名，仍只接受 HS256")
    void a03_algorithmConfusion_isRejected() {
        String token = AuthTestFixtures.sign(
                JWSAlgorithm.HS512,
                AuthTestFixtures.PRIMARY_KID,
                AuthTestFixtures.validClaims(USER_ID),
                AuthTestFixtures.hs512Secret());
        assertThatThrownBy(() -> codec.verify(token))
                .isInstanceOf(InvalidTokenException.class);
    }

    @Test
    @DisplayName("A-04 签名/载荷被篡改：拒绝")
    void a04_tamperedSignature_isRejected() {
        String token = codec.issue(USER_ID);
        String[] parts = token.split("\\.", -1);
        String tamperedPayload = flipFirstChar(parts[1]);
        String tampered = parts[0] + "." + tamperedPayload + "." + parts[2];
        assertThatThrownBy(() -> codec.verify(tampered))
                .isInstanceOf(InvalidTokenException.class);

        String tamperedSignature = flipFirstChar(parts[2]);
        assertThatThrownBy(() -> codec.verify(parts[0] + "." + parts[1] + "." + tamperedSignature))
                .isInstanceOf(InvalidTokenException.class);
    }

    @Test
    @DisplayName("A-05 kid 指向主密钥但用旧密钥签名：拒绝（按 kid 取密钥，不遍历全部密钥）")
    void a05_keyIdMismatch_isRejected() {
        String token = AuthTestFixtures.sign(
                JWSAlgorithm.HS256,
                AuthTestFixtures.PRIMARY_KID,
                AuthTestFixtures.validClaims(USER_ID),
                AuthTestFixtures.oldSecret());
        assertThatThrownBy(() -> codec.verify(token))
                .isInstanceOf(InvalidTokenException.class);
    }

    @Test
    @DisplayName("A-05 反向：旧 kid 用旧密钥签名可通过（密钥轮换期新旧并存）")
    void a05_oldKidWithOldKey_isAccepted() {
        String token = AuthTestFixtures.sign(
                JWSAlgorithm.HS256,
                AuthTestFixtures.OLD_KID,
                AuthTestFixtures.validClaims(USER_ID),
                AuthTestFixtures.oldSecret());
        assertThat(codec.verify(token)).isEqualTo(USER_ID);
    }

    @Test
    @DisplayName("A-06 未知 kid：拒绝，不回落默认密钥")
    void a06_unknownKid_isRejected() {
        String token = AuthTestFixtures.sign(
                JWSAlgorithm.HS256,
                "zzz",
                AuthTestFixtures.validClaims(USER_ID),
                AuthTestFixtures.primarySecret());
        assertThatThrownBy(() -> codec.verify(token))
                .isInstanceOf(InvalidTokenException.class);
    }

    @Test
    @DisplayName("A-06 kid 缺失：拒绝")
    void a06_missingKid_isRejected() {
        String token = AuthTestFixtures.sign(
                JWSAlgorithm.HS256,
                null,
                AuthTestFixtures.validClaims(USER_ID),
                AuthTestFixtures.primarySecret());
        assertThatThrownBy(() -> codec.verify(token))
                .isInstanceOf(InvalidTokenException.class);
    }

    @Test
    @DisplayName("A-07 已过期：拒绝")
    void a07_expired_isRejected() {
        Map<String, Object> claims = AuthTestFixtures.claims(
                USER_ID, AuthTestFixtures.NOW.minusSeconds(10_800),
                AuthTestFixtures.NOW.minusSeconds(3_600));
        String token = AuthTestFixtures.sign(
                JWSAlgorithm.HS256, AuthTestFixtures.PRIMARY_KID, claims,
                AuthTestFixtures.primarySecret());
        assertThatThrownBy(() -> codec.verify(token))
                .isInstanceOf(InvalidTokenException.class);
    }

    @Test
    @DisplayName("A-08 过期但在 60s 容忍窗口内：通过")
    void a08_expiredWithinSkew_isAccepted() {
        Map<String, Object> claims = AuthTestFixtures.claims(
                USER_ID, AuthTestFixtures.NOW.minusSeconds(7_230),
                AuthTestFixtures.NOW.minusSeconds(30));
        String token = AuthTestFixtures.sign(
                JWSAlgorithm.HS256, AuthTestFixtures.PRIMARY_KID, claims,
                AuthTestFixtures.primarySecret());
        assertThat(codec.verify(token)).isEqualTo(USER_ID);
    }

    @Test
    @DisplayName("A-08 补充：容忍窗口不得宽于 60s（过期 61s 即拒绝）")
    void a08_skewIsNotWiderThan60Seconds() {
        Map<String, Object> claims = AuthTestFixtures.claims(
                USER_ID, AuthTestFixtures.NOW.minusSeconds(7_261),
                AuthTestFixtures.NOW.minusSeconds(61));
        String token = AuthTestFixtures.sign(
                JWSAlgorithm.HS256, AuthTestFixtures.PRIMARY_KID, claims,
                AuthTestFixtures.primarySecret());
        assertThatThrownBy(() -> codec.verify(token))
                .isInstanceOf(InvalidTokenException.class);
    }

    @Test
    @DisplayName("A-09 iat 在未来：拒绝（防预签发令牌）")
    void a09_futureIssuedAt_isRejected() {
        Map<String, Object> claims = AuthTestFixtures.claims(
                USER_ID, AuthTestFixtures.NOW.plusSeconds(600),
                AuthTestFixtures.NOW.plusSeconds(7_800));
        String token = AuthTestFixtures.sign(
                JWSAlgorithm.HS256, AuthTestFixtures.PRIMARY_KID, claims,
                AuthTestFixtures.primarySecret());
        assertThatThrownBy(() -> codec.verify(token))
                .isInstanceOf(InvalidTokenException.class);
    }

    @Test
    @DisplayName("A-10 aud 不匹配：拒绝")
    void a10_wrongAudience_isRejected() {
        Map<String, Object> claims = AuthTestFixtures.validClaims(USER_ID);
        claims.put("aud", "other-app");
        String token = AuthTestFixtures.sign(
                JWSAlgorithm.HS256, AuthTestFixtures.PRIMARY_KID, claims,
                AuthTestFixtures.primarySecret());
        assertThatThrownBy(() -> codec.verify(token))
                .isInstanceOf(InvalidTokenException.class);
    }

    @Test
    @DisplayName("A-11 iss 不匹配：拒绝")
    void a11_wrongIssuer_isRejected() {
        Map<String, Object> claims = AuthTestFixtures.validClaims(USER_ID);
        claims.put("iss", "evil");
        String token = AuthTestFixtures.sign(
                JWSAlgorithm.HS256, AuthTestFixtures.PRIMARY_KID, claims,
                AuthTestFixtures.primarySecret());
        assertThatThrownBy(() -> codec.verify(token))
                .isInstanceOf(InvalidTokenException.class);
    }

    @ParameterizedTest
    @ValueSource(strings = {"abc", "-1", "0", "", "1.5", "999999999999999999999999"})
    @DisplayName("A-12 sub 非法（非数字 / 非正 / 空 / 溢出）：拒绝")
    void a12_invalidSubject_isRejected(String sub) {
        Map<String, Object> claims = AuthTestFixtures.validClaims(USER_ID);
        claims.put("sub", sub);
        String token = AuthTestFixtures.sign(
                JWSAlgorithm.HS256, AuthTestFixtures.PRIMARY_KID, claims,
                AuthTestFixtures.primarySecret());
        assertThatThrownBy(() -> codec.verify(token))
                .isInstanceOf(InvalidTokenException.class);
    }

    @Test
    @DisplayName("A-12 sub 缺失：拒绝（白名单精确匹配）")
    void a12_missingSubject_isRejected() {
        Map<String, Object> claims = AuthTestFixtures.validClaims(USER_ID);
        claims.remove("sub");
        String token = AuthTestFixtures.sign(
                JWSAlgorithm.HS256, AuthTestFixtures.PRIMARY_KID, claims,
                AuthTestFixtures.primarySecret());
        assertThatThrownBy(() -> codec.verify(token))
                .isInstanceOf(InvalidTokenException.class);
    }

    @Test
    @DisplayName("A-13 多余 claim（塞入 email）：拒绝——同时执行'禁止 PII 进令牌'")
    void a13_extraClaim_isRejected() {
        Map<String, Object> claims = AuthTestFixtures.validClaims(USER_ID);
        claims.put("email", "a@b.c");
        String token = AuthTestFixtures.sign(
                JWSAlgorithm.HS256, AuthTestFixtures.PRIMARY_KID, claims,
                AuthTestFixtures.primarySecret());
        assertThatThrownBy(() -> codec.verify(token))
                .isInstanceOf(InvalidTokenException.class);
    }

    // ------------------------------------------------------------------
    // 补充断言：结构异常、失败信息不泄露、TTL 冻结
    // ------------------------------------------------------------------

    static Stream<String> malformedTokens() {
        String good = AuthTestFixtures.codec().issue(USER_ID);
        String[] p = good.split("\\.", -1);
        return Stream.of(
                "", "   ", "a.b", "a.b.c.d", "a.b.", ".b.c",
                p[0] + "=." + p[1] + "." + p[2],          // 带 '=' padding 的 base64
                p[0] + "." + p[1] + ".." + p[2]);          // 多余段
    }

    @ParameterizedTest
    @MethodSource("malformedTokens")
    @DisplayName("补充断言：段数/空段/padding 异常的令牌全部拒绝")
    void malformedStructure_isRejected(String token) {
        assertThatThrownBy(() -> codec.verify(token))
                .isInstanceOf(InvalidTokenException.class);
    }

    @Test
    @DisplayName("补充断言：null / 空白令牌拒绝")
    void nullOrBlankToken_isRejected() {
        assertThatThrownBy(() -> codec.verify(null))
                .isInstanceOf(InvalidTokenException.class);
        assertThatThrownBy(() -> codec.verify("  "))
                .isInstanceOf(InvalidTokenException.class);
    }

    @Test
    @DisplayName("补充断言：所有失败原因对外统一为'凭证无效'，细节只在 reason() 里")
    void failureMessage_doesNotLeakReason() {
        String[] badTokens = {
                AuthTestFixtures.unsecuredToken("none", AuthTestFixtures.validClaims(USER_ID)),
                AuthTestFixtures.sign(JWSAlgorithm.HS256, "zzz",
                        AuthTestFixtures.validClaims(USER_ID), AuthTestFixtures.primarySecret()),
                "a.b.c"
        };
        for (String bad : badTokens) {
            try {
                codec.verify(bad);
                throw new AssertionError("本应被拒绝的令牌被接受");
            } catch (InvalidTokenException ex) {
                assertThat(ex.getMessage()).isEqualTo("凭证无效");
                assertThat(ex.getMessage())
                        .doesNotContain("kid", "alg", "签名", "过期", "结构", "reason");
                // reason 只供服务端日志，不为空且不出现在对外消息里
                assertThat(ex.reason()).isNotBlank();
                assertThat(ex.getMessage()).isNotEqualTo(ex.reason());
            }
        }
    }

    @Test
    @DisplayName("TTL 冻结：2 小时，签发令牌 exp-iat 恰为 7200 秒")
    void accessTokenTtl_isFrozenAtTwoHours() throws Exception {
        assertThat(JwtCodec.ACCESS_TOKEN_TTL).isEqualTo(Duration.ofHours(2));
        assertThat(codec.accessTokenTtlSeconds()).isEqualTo(7200L);

        Map<String, Object> payload = JWSObject.parse(codec.issue(USER_ID))
                .getPayload().toJSONObject();
        long iat = ((Number) payload.get("iat")).longValue();
        long exp = ((Number) payload.get("exp")).longValue();
        assertThat(exp - iat).isEqualTo(7200L);
        assertThat(Instant.ofEpochSecond(iat)).isEqualTo(AuthTestFixtures.NOW);
    }

    @Test
    @DisplayName("签发边界：userId <= 0 拒绝")
    void issue_rejectsNonPositiveUserId() {
        assertThatThrownBy(() -> codec.issue(0))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> codec.issue(-1))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    @DisplayName("iat/exp 类型错误（字符串而非数字）：拒绝")
    void nonNumericTimeClaims_areRejected() {
        Map<String, Object> claims = new LinkedHashMap<>(AuthTestFixtures.validClaims(USER_ID));
        claims.put("iat", "2026-01-01T00:00:00Z");
        String token = AuthTestFixtures.sign(
                JWSAlgorithm.HS256, AuthTestFixtures.PRIMARY_KID, claims,
                AuthTestFixtures.primarySecret());
        assertThatThrownBy(() -> codec.verify(token))
                .isInstanceOf(InvalidTokenException.class);
    }

    // ------------------------------------------------------------------

    private static String flipFirstChar(String value) {
        char first = value.charAt(0);
        char replacement = first == 'A' ? 'B' : 'A';
        return replacement + value.substring(1);
    }
}
