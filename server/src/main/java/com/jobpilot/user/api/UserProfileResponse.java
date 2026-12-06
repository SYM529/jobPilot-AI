package com.jobpilot.user.api;

import java.util.List;

import com.jobpilot.user.domain.UserProfile;

/**
 * 个人资料响应（E.2-B3）。
 *
 * <p><b>刻意不包含</b>：{@code id}、{@code userId}、{@code createdAt}。
 * 前两者是数据库内部标识（自增主键可用于枚举用户规模），
 * 身份由认证上下文提供，不应由响应体二次下发；{@code createdAt} 属审计字段，
 * 面向用户无意义。若后续产品确需展示，应在设计中明确后再加。
 *
 * @param headline       一句话标题
 * @param summary        自我描述
 * @param location       所在地
 * @param targetRoles    目标角色
 * @param workplacePrefs 工作方式偏好
 */
public record UserProfileResponse(
        String headline,
        String summary,
        String location,
        List<String> targetRoles,
        List<String> workplacePrefs) {

    /**
     * 领域对象 → 响应。
     *
     * <p><b>空值呈现（E.2-D1 U-7 正式裁决）</b>：null 直接透传——
     * 领域把"空数组"归一为 {@code null}，响应体同步呈现 {@code null}，
     * 客户端不会看到 {@code null} 与 {@code []} 两种空表示。
     */
    public static UserProfileResponse from(UserProfile profile) {
        return new UserProfileResponse(
                profile.headline(),
                profile.summary(),
                profile.location(),
                profile.targetRoles(),
                profile.workplacePrefs());
    }
}
