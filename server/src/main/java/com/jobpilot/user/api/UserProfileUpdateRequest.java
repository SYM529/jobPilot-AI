package com.jobpilot.user.api;

import java.util.List;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

/**
 * 个人资料更新请求（E.2-B3）。
 *
 * <p><b>边界</b>：
 * <ul>
 *   <li><b>不含</b> {@code userId} / {@code id} / 租户字段 —— 客户端无法指定"改谁的档案"；</li>
 *   <li>字段与 {@code user_profiles} 的内容列一一对应，但不暴露列名、列类型与主键；</li>
 *   <li><b>PUT 整体替换语义</b>（E.2-B1 Q-C 已裁决）：
 *       <b>字段缺省</b>、<b>显式 {@code null}</b>、<b>空字符串</b>三者都表示"清空该字段"。
 *       三种形态不区分，因为 PUT 的语义是"用请求体完整替换资源"；</li>
 *   <li>清空是真正的清空（存 {@code null}），不会保留原值——
 *       这正是"部分更新"做不到的事，也是本 DTO 改为 PUT 的原因。</li>
 * </ul>
 *
 * <p><b>未知字段策略</b>：显式设为拒绝（{@code ignoreUnknown = false}）。
 * Spring Boot 默认<b>忽略</b>未知字段，会导致前端字段名写错却静默成功；
 * 这里改为 400，把错误暴露在开发期。
 *
 * @param headline       一句话标题，≤200（候选长度）
 * @param summary        自我描述，≤2000 字符（E.2-D1 U-3 正式裁决；按字符数而非 UTF-8 字节计）
 * @param location       所在地，≤128（候选长度）
 * @param targetRoles    目标角色，≤20 项 × 每项 ≤100 字符（E.2-D1 U-4；字符串数组，U-6）
 * @param workplacePrefs 工作方式偏好，同上
 */
@JsonIgnoreProperties(ignoreUnknown = false)
public record UserProfileUpdateRequest(
        @Size(max = 200, message = "headline 长度不得超过 200")
        String headline,

        @Size(max = 2000, message = "summary 长度不得超过 2000")
        String summary,

        @Size(max = 128, message = "location 长度不得超过 128")
        String location,

        @Size(max = 20, message = "targetRoles 最多 20 项")
        List<@NotBlank(message = "targetRoles 不允许空白元素")
                @Size(max = 100, message = "targetRoles 单项长度不得超过 100") String> targetRoles,

        @Size(max = 20, message = "workplacePrefs 最多 20 项")
        List<@NotBlank(message = "workplacePrefs 不允许空白元素")
                @Size(max = 100, message = "workplacePrefs 单项长度不得超过 100") String> workplacePrefs) {
}
