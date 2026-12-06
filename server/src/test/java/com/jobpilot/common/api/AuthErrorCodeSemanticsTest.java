package com.jobpilot.common.api;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.EnumSet;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

/**
 * T-5 / 提示词§5 第 13 项：认证错误码语义区分（E.2-C2-a）。
 *
 * <p>这里的风险不是"码值写错"（{@code ApiErrorCodeContractTest} 已机械校验前三位==HTTP），
 * 而是<b>语义被混用</b>：把并发冲突当 401、把账号停用当 403、把配置缺失当 401。
 * 后者会让客户端做出错误动作（反复重登 / 探测账号 / 掩盖运维故障），所以逐条锁定。
 */
class AuthErrorCodeSemanticsTest {

    /** C2-a 新增/涉及的认证相关码。 */
    private static final EnumSet<ApiErrorCode> AUTH_CODES = EnumSet.of(
            ApiErrorCode.UNAUTHENTICATED,
            ApiErrorCode.INVALID_CREDENTIALS,
            ApiErrorCode.REFRESH_TOKEN_INVALID,
            ApiErrorCode.REFRESH_TOKEN_REUSED,
            ApiErrorCode.CONCURRENT_REFRESH,
            ApiErrorCode.EMAIL_ALREADY_EXISTS,
            ApiErrorCode.ACCOUNT_DISABLED,
            ApiErrorCode.DEPENDENCY_UNAVAILABLE);

    @ParameterizedTest
    @EnumSource(value = ApiErrorCode.class, names = {
            "UNAUTHENTICATED", "INVALID_CREDENTIALS", "REFRESH_TOKEN_INVALID",
            "REFRESH_TOKEN_REUSED", "CONCURRENT_REFRESH", "EMAIL_ALREADY_EXISTS",
            "ACCOUNT_DISABLED", "DEPENDENCY_UNAVAILABLE"})
    @DisplayName("每个认证码：五位制且前三位 == HTTP 状态")
    void authCodes_matchHttpStatus(ApiErrorCode code) {
        assertThat(code.code()).isBetween(10_000, 99_999);
        assertThat(code.code() / 100).isEqualTo(code.httpStatus().value());
    }

    @Test
    @DisplayName("401：无效或过期凭证（令牌类 4 个码全部落在 401）")
    void unauthenticated_is401() {
        assertThat(ApiErrorCode.UNAUTHENTICATED.code()).isEqualTo(40101);
        assertThat(ApiErrorCode.INVALID_CREDENTIALS.httpStatus().value()).isEqualTo(401);
        assertThat(ApiErrorCode.REFRESH_TOKEN_INVALID.httpStatus().value()).isEqualTo(401);
        assertThat(ApiErrorCode.REFRESH_TOKEN_REUSED.httpStatus().value()).isEqualTo(401);
    }

    @Test
    @DisplayName("409：并发 refresh 冲突，且不是 401")
    void concurrentRefresh_is409() {
        assertThat(ApiErrorCode.CONCURRENT_REFRESH.code()).isEqualTo(40901);
        assertThat(ApiErrorCode.CONCURRENT_REFRESH.httpStatus().value()).isEqualTo(409);
        assertThat(ApiErrorCode.CONCURRENT_REFRESH.code() / 100).isNotEqualTo(401);
    }

    @Test
    @DisplayName("422：密码正确但账户停用；不得误用 403（登录阶段尚未认证）")
    void accountDisabled_is422Not403() {
        assertThat(ApiErrorCode.ACCOUNT_DISABLED.code()).isEqualTo(42202);
        assertThat(ApiErrorCode.ACCOUNT_DISABLED.httpStatus().value()).isEqualTo(422);
        assertThat(ApiErrorCode.ACCOUNT_DISABLED.code()).isNotEqualTo(40301);
    }

    @Test
    @DisplayName("503：认证依赖不可用 / 未配置，绝不返回 401（一次抖动不能让全体用户掉线）")
    void dependencyUnavailable_is503Not401() {
        assertThat(ApiErrorCode.DEPENDENCY_UNAVAILABLE.code()).isEqualTo(50301);
        assertThat(ApiErrorCode.DEPENDENCY_UNAVAILABLE.httpStatus().value()).isEqualTo(503);
        assertThat(ApiErrorCode.DEPENDENCY_UNAVAILABLE.code() / 100).isNotEqualTo(401);
    }

    @Test
    @DisplayName("四类语义的状态码互不相同，且码值互不相同")
    void fourSemantics_areDistinct() {
        int[] statuses = {
                ApiErrorCode.UNAUTHENTICATED.httpStatus().value(),
                ApiErrorCode.CONCURRENT_REFRESH.httpStatus().value(),
                ApiErrorCode.ACCOUNT_DISABLED.httpStatus().value(),
                ApiErrorCode.DEPENDENCY_UNAVAILABLE.httpStatus().value()};
        assertThat(statuses).containsExactly(401, 409, 422, 503).doesNotHaveDuplicates();

        assertThat(AUTH_CODES).hasSize(8);
        assertThat(AUTH_CODES.stream().map(ApiErrorCode::code).distinct().count()).isEqualTo(8);
    }

    @Test
    @DisplayName("对外文案不泄露令牌失败原因；409/401 的重放与冲突文案可区分")
    void messages_doNotLeakReasonsAndAreActionable() {
        assertThat(ApiErrorCode.UNAUTHENTICATED.defaultMessage()).isEqualTo("凭证无效");
        assertThat(ApiErrorCode.UNAUTHENTICATED.defaultMessage())
                .doesNotContain("过期", "签名", "kid", "iss", "aud", "sub");

        // 409 提示"重试"（串行重试一次）；401 重放提示"终止会话"（family 已撤销）
        assertThat(ApiErrorCode.CONCURRENT_REFRESH.defaultMessage()).contains("重试");
        assertThat(ApiErrorCode.REFRESH_TOKEN_REUSED.defaultMessage()).doesNotContain("请重试");
        assertThat(ApiErrorCode.REFRESH_TOKEN_REUSED.defaultMessage()).contains("终止");
    }

    @Test
    @DisplayName("登录失败与令牌无效同属 401 但文案不同，且都不区分'用户不存在'与'密码错误'")
    void invalidCredentials_doesNotEnableEnumeration() {
        assertThat(ApiErrorCode.INVALID_CREDENTIALS.defaultMessage()).isEqualTo("邮箱或密码错误");
        assertThat(ApiErrorCode.INVALID_CREDENTIALS.defaultMessage())
                .isNotEqualTo(ApiErrorCode.UNAUTHENTICATED.defaultMessage())
                .doesNotContain("不存在", "未注册");
    }
}
