package com.jobpilot.claim.repository;

import java.util.Map;

import com.jobpilot.claim.domain.ClaimLocator;

import tools.jackson.databind.json.JsonMapper;

/**
 * {@code claim_evidence.locator} 的 JSON 编解码。
 *
 * <p>键名与冻结设计一致：{@code page / paragraph / char_start / char_end}（ddl-spec §6.2）。
 * <b>读到缺键或类型不对一律抛异常</b>，不给默认值——定位信息缺失的证据等于不可核对，
 * 静默补 0 会制造"看起来有定位、实际指向第 0 个字符"的假证据。
 *
 * <p><b>可空与缺键的区别（E.9-R2）</b>：{@code page} 与 {@code paragraph} 都允许显式
 * {@code null}（JSON 中的 {@code null} 字面量），但<b>键必须存在</b>。
 * "缺键"= 结构不完整 → 拒绝；"显式 null"= 已知无法确定 → 接受并原样保留。
 * 解析后 {@code null} 仍是 {@code null}，<b>绝不折算成 0 或 1</b>。
 *
 * <p><b>基数（E.9-R1）</b>：{@code paragraph} 为 1-based，第一段是 {@code 1}；
 * 0 与负数在 {@link ClaimLocator} 构造时被拒绝。
 *
 * <p>写入端手工拼装：四个字段全是数字或 null，不涉及字符串转义，
 * 因此比引入注解映射更可控（也避免 Jackson 3 注解包迁移的不确定性）。
 */
public final class LocatorJson {

    private LocatorJson() {
    }

    /** 序列化为 JSON 文本（四个键恒存在，null 值写 {@code null} 字面量）。 */
    public static String write(ClaimLocator locator) {
        return "{\"page\":" + (locator.page() == null ? "null" : locator.page().toString())
                + ",\"paragraph\":"
                + (locator.paragraph() == null ? "null" : locator.paragraph().toString())
                + ",\"char_start\":" + locator.charStart()
                + ",\"char_end\":" + locator.charEnd() + "}";
    }

    /** 解析；结构不完整即抛异常（四键缺任一都拒绝）。 */
    @SuppressWarnings("unchecked")
    public static ClaimLocator read(JsonMapper json, String raw) {
        if (raw == null || raw.isBlank()) {
            throw new IllegalArgumentException("locator 为空");
        }
        Map<String, Object> map = (Map<String, Object>) json.readValue(raw, Map.class);
        if (!map.containsKey("paragraph") || !map.containsKey("char_start")
                || !map.containsKey("char_end") || !map.containsKey("page")) {
            throw new IllegalArgumentException("locator 缺少四要素键：page/paragraph/char_start/char_end");
        }
        // page / paragraph 允许显式 null（toInteger），char_* 必须是真实整数（requireInt）
        return new ClaimLocator(
                toInteger(map.get("page"), "page"),
                toInteger(map.get("paragraph"), "paragraph"),
                requireInt(map.get("char_start"), "char_start"),
                requireInt(map.get("char_end"), "char_end"));
    }

    private static Integer toInteger(Object value, String field) {
        if (value == null) {
            return null;
        }
        return requireInt(value, field);
    }

    private static int requireInt(Object value, String field) {
        if (value == null) {
            throw new IllegalArgumentException("locator." + field + " 不能为 null");
        }
        if (!(value instanceof Number number)) {
            throw new IllegalArgumentException("locator." + field + " 必须是整数");
        }
        long asLong = number.longValue();
        if (asLong != number.intValue()) {
            throw new IllegalArgumentException("locator." + field + " 超出 int 范围");
        }
        return number.intValue();
    }
}
