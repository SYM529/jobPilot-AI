package com.jobpilot.common.api;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Instant;
import java.util.List;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import tools.jackson.databind.json.JsonMapper;

/**
 * 统一响应包络契约测试（E.2-B2）。
 *
 * <p>守三件事（对应 {@code api-convention.md} §2.1 / §2.4 修订后的条款）：
 * <ol>
 *   <li>{@code timestamp} 的格式、时区、单位——必须是 UTC ISO-8601、以 {@code Z} 结尾、毫秒精度；</li>
 *   <li>失败响应的 {@code data} 恒为 {@code null}；</li>
 *   <li>参数校验失败是<b>唯一</b>例外，且形状必须是 {@code {"errors":[...]}}，
 *       不是裸数组——否则 §2.4 允许的扩展点就形同虚设。</li>
 * </ol>
 */
class ApiResponseContractTest {

    /** UTC ISO-8601，毫秒精度（秒为整时不带小数），必须以 Z 结尾。 */
    private static final String TIMESTAMP_PATTERN =
            "\\d{4}-\\d{2}-\\d{2}T\\d{2}:\\d{2}:\\d{2}(\\.\\d{3})?Z";

    private static final JsonMapper MAPPER = JsonMapper.builder().build();

    // ------------------------------------------------------------------
    // 成功响应
    // ------------------------------------------------------------------

    @Test
    @DisplayName("成功：code=0、message=OK、data 透传、requestId 原样保留")
    void ok_carriesDataAndRequestId() {
        ApiResponse<String> response = ApiResponse.ok("payload", "req-1");

        assertThat(response.code()).isZero();
        assertThat(response.message()).isEqualTo("OK");
        assertThat(response.data()).isEqualTo("payload");
        assertThat(response.requestId()).isEqualTo("req-1");
    }

    @Test
    @DisplayName("成功（无数据）：data 为 null，且字段本身存在")
    void okWithoutData_dataIsNull() {
        ApiResponse<Void> response = ApiResponse.ok("req-2");

        assertThat(response.data()).isNull();
        assertThat(response.requestId()).isEqualTo("req-2");
    }

    // ------------------------------------------------------------------
    // timestamp 格式（R-3 的落地证明）
    // ------------------------------------------------------------------

    @Test
    @DisplayName("timestamp：UTC ISO-8601、以 Z 结尾、毫秒精度，可被 Instant 解析")
    void timestamp_isUtcIso8601() {
        String ts = ApiResponse.ok("req").timestamp();

        assertThat(ts).matches(TIMESTAMP_PATTERN);
        assertThat(ts).endsWith("Z");
        // 不抛异常即说明是合法 ISO-8601
        Instant parsed = Instant.parse(ts);
        assertThat(parsed).isNotNull();
    }

    @Test
    @DisplayName("timestamp：不含本地时区偏移（不得出现 +08:00 之类）")
    void timestamp_hasNoLocalOffset() {
        String ts = ApiResponse.error(ApiErrorCode.INTERNAL_ERROR, null, "req").timestamp();

        assertThat(ts).doesNotContain("+");
        assertThat(ts).doesNotContain("CST");
        assertThat(ts).endsWith("Z");
    }

    // ------------------------------------------------------------------
    // 失败响应
    // ------------------------------------------------------------------

    @Test
    @DisplayName("普通失败：data 恒为 null（§2.4）")
    void error_dataIsNull() {
        ApiResponse<Void> response =
                ApiResponse.error(ApiErrorCode.NOT_FOUND, "找不到", "req-3");

        assertThat(response.code()).isEqualTo(40401);
        assertThat(response.message()).isEqualTo("找不到");
        assertThat(response.data()).isNull();
    }

    @Test
    @DisplayName("普通失败：未传 message 时回落到错误码默认文案")
    void error_fallsBackToDefaultMessage() {
        ApiResponse<Void> response = ApiResponse.error(ApiErrorCode.INTERNAL_ERROR, null, "req");

        assertThat(response.message()).isEqualTo(ApiErrorCode.INTERNAL_ERROR.defaultMessage());
    }

    @Test
    @DisplayName("校验失败：data 是 FieldErrorPayload，非裸数组")
    void validationError_dataIsObjectNotArray() {
        ApiResponse<FieldErrorPayload> response = ApiResponse.validationError(
                ApiErrorCode.INVALID_ARGUMENT,
                null,
                List.of(new FieldViolation("email", "格式不正确")),
                "req-4");

        assertThat(response.code()).isEqualTo(40001);
        assertThat(response.data()).isInstanceOf(FieldErrorPayload.class);
        assertThat(response.data().errors()).hasSize(1);
        assertThat(response.data().errors().get(0).field()).isEqualTo("email");
    }

    @Test
    @DisplayName("校验失败：序列化后形状为 data.errors[*]，且 data 不是数组")
    void validationError_serializesToNestedErrors() {
        ApiResponse<FieldErrorPayload> response = ApiResponse.validationError(
                ApiErrorCode.INVALID_ARGUMENT,
                "请求参数校验失败",
                List.of(new FieldViolation("name", "不能为空")),
                "req-5");

        String json = MAPPER.writeValueAsString(response);

        assertThat(json).contains("\"errors\":[");
        assertThat(json).contains("\"field\":\"name\"");
        // data 必须是对象开头（{），若是裸数组会以 "data":[ 出现
        assertThat(json).doesNotContain("\"data\":[");
        assertThat(json).contains("\"requestId\":\"req-5\"");
    }

    @Test
    @DisplayName("FieldErrorPayload 做防御性拷贝：外部修改不影响载荷")
    void fieldErrorPayload_defensivelyCopies() {
        java.util.List<FieldViolation> mutable =
                new java.util.ArrayList<>(List.of(new FieldViolation("a", "b")));

        FieldErrorPayload payload = new FieldErrorPayload(mutable);
        mutable.clear();

        assertThat(payload.errors()).hasSize(1);
    }
}
