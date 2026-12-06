package com.jobpilot.user.domain;

import java.util.List;

/**
 * 个人档案<b>写入意图</b>（E.2-D2，依据 E.2-D1 正式裁决 U-2/U-3/U-4/U-6/U-7）。
 *
 * <p>为什么需要这个类型：upsert 语义下，"档案尚不存在"时没有 {@code id}/{@code createdAt}
 * 可填——而 {@link UserProfile} 构造器要求二者非空（读路径的不变量）。把"待写入的内容"
 * 与"已持久化的行"分开建模，仓储的原子 upsert 就不需要伪造主键或时间戳。
 *
 * <p><b>归一规则与 {@link UserProfile} 完全同源</b>（复用其包内静态方法，单份实现）：
 * <ul>
 *   <li>字符串：trim → 空白归 {@code null}；</li>
 *   <li>列表：{@code null} / 缺省 / 空数组统一归 {@code null}（U-7：响应呈现 {@code null}）；
 *       含 {@code null}/空白元素拒绝；</li>
 *   <li><b>上限（本类型强制，读路径 {@link UserProfile} 不强制）</b>：
 *       {@code summary ≤ 2000} 字符（U-3）、数组 ≤ 20 项（U-4）、每项 ≤ 100 字符（U-4）。
 *       只约束输入路径的原因：数据库列（TEXT/JSON）物理上可容纳更长的历史数据，
 *       读路径抛异常会让 GET 对合法存量数据失败——校验是写路径的职责。</li>
 * </ul>
 *
 * <p><b>字符计数</b>：按 Java {@code String.length()}（UTF-16 码元）计——
 * 增补字符（如 emoji）计 2。该计数<b>等于或严于</b> MySQL utf8mb4 的"字符"语义
 * （MySQL 对增补字符计 1），因此 Java 校验通过 ⇒ 数据库列不可能被超出，无静默截断。
 * 刻意<b>不</b>按 UTF-8 字节数计数（U-3 明确为"2000 字符"而非 2000 字节）。
 *
 * <p><b>不含</b> {@code id}/{@code userId}/{@code createdAt}：归属由仓储方法的
 * {@code userId} 参数唯一决定（请求体任何形态都无法指定归属，见 DTO 注释）。
 *
 * @param headline       一句话标题，≤200（候选长度，既有规则）
 * @param summary        自我描述，≤2000 字符（U-3）
 * @param location       所在地，≤128（候选长度，既有规则）
 * @param targetRoles    目标角色，≤20 项 × 100 字符（U-4/U-6：字符串数组）
 * @param workplacePrefs 工作方式偏好，同上
 */
public record UserProfileDraft(
        String headline,
        String summary,
        String location,
        List<String> targetRoles,
        List<String> workplacePrefs) {

    /** {@code summary} 最大长度（E.2-D1 U-3）：2000 字符（UTF-16 码元）。 */
    public static final int SUMMARY_MAX_LENGTH = 2000;

    /** 每个数组字段的最大项数（E.2-D1 U-4）。 */
    public static final int LIST_MAX_ITEMS = 20;

    /** 数组元素的最大长度（E.2-D1 U-4）：100 字符（UTF-16 码元）。 */
    public static final int LIST_ELEMENT_MAX_LENGTH = 100;

    public UserProfileDraft {
        headline = UserProfile.trimToNull(headline, UserProfile.HEADLINE_MAX_LENGTH, "headline");
        summary = UserProfile.trimToNull(summary, SUMMARY_MAX_LENGTH, "summary");
        location = UserProfile.trimToNull(location, UserProfile.LOCATION_MAX_LENGTH, "location");
        targetRoles = normalizeList(targetRoles, "targetRoles");
        workplacePrefs = normalizeList(workplacePrefs, "workplacePrefs");
    }

    /**
     * 列表归一 = {@link UserProfile#normalizeList}（空数组→null、空白元素拒绝、不可变拷贝）
     * <b>加上</b> D1 U-4 的数量与元素长度上限。
     */
    private static List<String> normalizeList(List<String> values, String field) {
        if (values != null) {
            if (values.size() > LIST_MAX_ITEMS) {
                throw new IllegalArgumentException(field + " 最多 " + LIST_MAX_ITEMS + " 项");
            }
            for (String value : values) {
                if (value != null && value.length() > LIST_ELEMENT_MAX_LENGTH) {
                    throw new IllegalArgumentException(
                            field + " 单项长度不得超过 " + LIST_ELEMENT_MAX_LENGTH);
                }
            }
        }
        return UserProfile.normalizeList(values, field);
    }
}
