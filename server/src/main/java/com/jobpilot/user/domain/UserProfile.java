package com.jobpilot.user.domain;

import java.time.Instant;
import java.util.List;
import java.util.Objects;

/**
 * 用户职业档案（E.2-B2）。
 *
 * <p><b>字段来源</b>：{@code phase-d-database-design.md} §2.2
 * （{@code headline, summary, location, years_experience, target_roles(JSON), workplace_prefs(JSON)}）；
 * {@code id / user_id / UQ(user_id) / idx_user} 见 {@code phase-d-ddl-spec.md} §3.2。
 *
 * <p><b>刻意未纳入</b>：{@code years_experience} —— 规格 §3.2 标注【待决】Q-05
 * （存储形态为整数年 / 月 / 小数<b>无依据</b>），且 DB §4 明确"以 claims 为准，profile 只做展示"。
 * 在形态未定前纳入会污染持久化设计，因此<b>不含</b>该字段。
 *
 * <p><b>候选约定</b>（规格【候选】，已采用待确认）：{@code headline VARCHAR(200)}、
 * {@code location VARCHAR(128)}、{@code summary TEXT}。
 *
 * <p><b>更新语义（E.2-B1 Q-C 已裁决：PUT 整体替换）</b>：
 * 见 {@link #replace(String, String, String, List, List)}。区别要点是
 * <b>{@code null} 表示"清空该字段"</b>，而非"不修改"——后者会导致字段永远无法被清空。
 *
 * <p><b>Provisional（本实现的最小假设，可回滚）</b>：
 * G-JSON：{@code target_roles / workplace_prefs} 的 JSON <b>结构</b>未定义，
 * 暂以「字符串数组」表达；若裁决为对象数组，需同步调整 DTO 与前端。
 *
 * <p><b>与 users 的关系</b>：{@code UNIQUE(user_id)} 表一对一；{@code user_id} 既是对用户的归属，
 * 也是<b>隔离键</b> —— 任何查询都必须带 {@code user_id}。
 *
 * @param id           主键
 * @param userId       归属用户（1:1，隔离键）
 * @param headline     一句话标题，可空
 * @param summary      自我描述，可空
 * @param location     所在地，可空
 * @param targetRoles  目标角色（JSON，暂按字符串数组）
 * @param workplacePrefs 工作方式偏好（JSON，暂按字符串数组）
 * @param createdAt    创建时间（UTC）
 */
public record UserProfile(
        long id,
        long userId,
        String headline,
        String summary,
        String location,
        List<String> targetRoles,
        List<String> workplacePrefs,
        Instant createdAt) {

    /** {@code headline} 最大长度：规格 §3.2【候选】200。 */
    public static final int HEADLINE_MAX_LENGTH = 200;

    /** {@code location} 最大长度：规格 §3.2【候选】128。 */
    public static final int LOCATION_MAX_LENGTH = 128;

    public UserProfile {
        if (id <= 0) {
            throw new IllegalArgumentException("profile id 必须为正整数");
        }
        if (userId <= 0) {
            throw new IllegalArgumentException("userId 必须为正整数");
        }
        headline = trimToNull(headline, HEADLINE_MAX_LENGTH, "headline");
        location = trimToNull(location, LOCATION_MAX_LENGTH, "location");
        // summary 对应 TEXT 列：字符上限由数据库字节长度决定，这里不设人为上限，
        // 但必须与 headline/location 一样 trim —— 否则首尾空白会原样入库，
        // 导致"看起来一样的两条记录实际不等"（E.2-B1 发现的不一致）
        if (summary != null) {
            summary = summary.trim();
            if (summary.isEmpty()) {
                summary = null;
            }
        }
        targetRoles = normalizeList(targetRoles, "targetRoles");
        workplacePrefs = normalizeList(workplacePrefs, "workplacePrefs");
        Objects.requireNonNull(createdAt, "createdAt 不能为 null");
    }

    /**
     * 按 <b>PUT 整体替换</b> 语义生成新实例（E.2-B1 Q-C 已裁决）。
     *
     * <p><b>四种输入的语义（这是本方法的唯一契约）</b>：
     * <table border="1">
     *   <caption>输入 → 结果</caption>
     *   <tr><th>请求中的形态</th><th>结果</th></tr>
     *   <tr><td>字段缺省（JSON 中不出现）</td><td>清空（存 {@code null}）</td></tr>
     *   <tr><td>显式 {@code null}</td><td>清空（存 {@code null}）</td></tr>
     *   <tr><td>空字符串 / 全空白字符串</td><td>清空（trim 后为空 ⇒ {@code null}）</td></tr>
     *   <tr><td>非空字符串</td><td>trim 后存储</td></tr>
     * </table>
     *
     * <p><b>为什么缺省也等于清空</b>：PUT 的语义是"用请求体完整替换资源"。若把缺省解释为
     * "不修改"，就退化成 PATCH，且永远无法清空字段（清空只能靠 {@code ""}，而 {@code ""}
     * 与合法空值无法区分）——这正是 E.2-B 遗留的缺陷。
     *
     * <p><b>列表语义</b>：{@code null}、缺省、空数组 {@code []} 三者<b>统一归一为 {@code null}</b>，
     * 表示"未填写"。刻意不区分 {@code []} 与 {@code null}：两者在业务上都是"没有该项"，
     * 保留两种表示会在库里产生 {@code NULL} 与 {@code '[]'} 两个真相。
     *
     * <p><b>不可替换的字段</b>：{@code id} / {@code userId} / {@code createdAt} 由本对象携带，
     * 不接受外部传入——否则等于允许客户端改写主键与归属。
     *
     * @return 新实例（不修改原对象）
     * @throws IllegalArgumentException 字符串超长，或列表含空白元素
     */
    public UserProfile replace(
            String newHeadline,
            String newSummary,
            String newLocation,
            List<String> newTargetRoles,
            List<String> newWorkplacePrefs) {
        return new UserProfile(
                id,
                userId,
                newHeadline,
                newSummary,
                newLocation,
                newTargetRoles,
                newWorkplacePrefs,
                createdAt);
    }

    /** （包内共享，供 {@link UserProfileDraft} 复用同一套归一规则。） */
    static String trimToNull(String value, int maxLength, String field) {
        if (value == null) {
            return null;
        }
        String trimmed = value.trim();
        if (trimmed.isEmpty()) {
            return null;
        }
        if (trimmed.length() > maxLength) {
            throw new IllegalArgumentException(field + " 长度不得超过 " + maxLength);
        }
        return trimmed;
    }

    /**
     * （包内共享，供 {@link UserProfileDraft} 复用同一套归一规则。）
     * 列表归一：{@code null} 与空数组都返回 {@code null}；含 {@code null}/空白元素则拒绝。
     *
     * <p>空数组归一到 {@code null} 是为了避免"两种空表示"（见 {@link #replace} 的列表语义）。
     * 元素空白<b>拒绝而非丢弃</b>：静默丢弃会让"我提交了 5 项却只存了 3 项"变得不可见。
     */
    static List<String> normalizeList(List<String> values, String field) {
        if (values == null || values.isEmpty()) {
            return null;
        }
        for (String value : values) {
            if (value == null || value.isBlank()) {
                throw new IllegalArgumentException(field + " 不允许包含空白元素");
            }
        }
        return List.copyOf(values);
    }
}
