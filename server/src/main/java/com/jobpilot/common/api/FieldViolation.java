package com.jobpilot.common.api;

/**
 * 字段级校验失败明细（E.2-A1）。
 *
 * <p>仅承载"哪个字段、为什么不合法"，用于让调用方修正请求；
 * <b>不包含</b>异常类型、堆栈、受限值或任何内部实现信息。
 *
 * @param field  字段名（Bean Validation 的路径，如 {@code name}、{@code items[0].url}）
 * @param reason 面向调用方的原因描述
 */
public record FieldViolation(String field, String reason) {
}
