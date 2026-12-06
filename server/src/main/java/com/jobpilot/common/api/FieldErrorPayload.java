package com.jobpilot.common.api;

import java.util.List;
import java.util.Objects;

/**
 * 参数校验失败的 {@code data} 载荷（E.2-B2，落实 {@code api-convention.md} §2.4 的唯一例外）。
 *
 * <p><b>为什么不是裸数组</b>：若 {@code data} 直接是 {@code [...]}，将来想加
 * {@code retryAfter}、{@code trace} 等兄弟字段时无处安放，只能破坏兼容性。
 * 包一层 {@code {"errors": [...]}} 是向前兼容的最小代价。
 *
 * <p><b>为什么单独建类而不是用 {@code Map}</b>：类型明确才可能被序列化测试断言，
 * 也才能阻止"顺手塞一个别的东西进去"。
 *
 * @param errors 字段级明细；不得为空列表（无违规就不该走这条路径）
 */
public record FieldErrorPayload(List<FieldViolation> errors) {

    public FieldErrorPayload {
        Objects.requireNonNull(errors, "errors 不能为 null");
        errors = List.copyOf(errors);
    }
}
