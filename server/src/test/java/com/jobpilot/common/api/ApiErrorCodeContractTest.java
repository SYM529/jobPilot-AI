package com.jobpilot.common.api;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.HashSet;
import java.util.Set;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

/**
 * 错误码守卫测试（E.2-B2）。
 *
 * <p><b>存在意义</b>：五位制的全部价值在于"code 前三位 == HTTP 状态"这条性质。
 * 若只写在文档里，下一次新增错误码时很容易随手写个 {@code 40005} 配 {@code 422}——
 * 没人会发现，直到前端按 code 分类处理时才炸。本类把这条件质变成断言。
 *
 * <p>它同时守三条历史教训：
 * <ol>
 *   <li>不得回退到四位制（{@code code < 10000} 即失败）；</li>
 *   <li>不得重复码值（复制粘贴是主要来源）；</li>
 *   <li>不得删除既有错误场景（枚举项数只允许增加）。</li>
 * </ol>
 */
class ApiErrorCodeContractTest {

    /** 迁移时已存在的错误码数量（不含 SUCCESS）。新增码会使此数变大，删除会使其变小。 */
    private static final int MIN_ERROR_CODES = 10;

    @Test
    @DisplayName("SUCCESS 固定为 0（成功不是错误，不占用 HTTP 状态段）")
    void success_isZero() {
        assertThat(ApiErrorCode.SUCCESS.code()).isZero();
        assertThat(ApiErrorCode.SUCCESS.httpStatus().value()).isEqualTo(200);
    }

    @ParameterizedTest
    @EnumSource(ApiErrorCode.class)
    @DisplayName("每个非 SUCCESS 的码：五位数字，且前三位等于其 HTTP 状态码")
    void everyCode_isFiveDigitsAndMatchesHttpStatus(ApiErrorCode errorCode) {
        if (errorCode == ApiErrorCode.SUCCESS) {
            return;
        }
        int code = errorCode.code();
        int http = errorCode.httpStatus().value();

        assertThat(code)
                .as("%s 的码 %d 必须是五位（10000..99999），不得回退到四位制", errorCode.name(), code)
                .isBetween(10_000, 99_999);

        assertThat(code / 100)
                .as("%s 的码 %d 前三位应等于 HTTP %d", errorCode.name(), code, http)
                .isEqualTo(http);
    }

    @ParameterizedTest
    @EnumSource(ApiErrorCode.class)
    @DisplayName("每个码的默认消息非空（避免前端展示空白错误）")
    void everyCode_hasNonBlankDefaultMessage(ApiErrorCode errorCode) {
        assertThat(errorCode.defaultMessage()).isNotBlank();
    }

    @Test
    @DisplayName("码值唯一（复制粘贴新增码是最常见的重复来源）")
    void codesAreUnique() {
        Set<Integer> seen = new HashSet<>();
        for (ApiErrorCode errorCode : ApiErrorCode.values()) {
            assertThat(seen.add(errorCode.code()))
                    .as("码 %d 重复（%s）", errorCode.code(), errorCode.name())
                    .isTrue();
        }
    }

    @Test
    @DisplayName("错误码数量不减少（不得为让测试通过而删除既有错误场景）")
    void errorCodeCountDoesNotShrink() {
        long count = 0;
        for (ApiErrorCode errorCode : ApiErrorCode.values()) {
            if (errorCode != ApiErrorCode.SUCCESS) {
                count++;
            }
        }
        assertThat(count).isGreaterThanOrEqualTo(MIN_ERROR_CODES);
    }

    @Test
    @DisplayName("三个补登区间（405/415/501）确有对应码——R-1 修订的落地证明")
    void newlyAddedIntervalsArePresent() {
        assertThat(ApiErrorCode.METHOD_NOT_ALLOWED.code() / 100).isEqualTo(405);
        assertThat(ApiErrorCode.UNSUPPORTED_MEDIA_TYPE.code() / 100).isEqualTo(415);
        assertThat(ApiErrorCode.NOT_IMPLEMENTED.code() / 100).isEqualTo(501);
    }
}
