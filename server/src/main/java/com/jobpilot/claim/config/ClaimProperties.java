package com.jobpilot.claim.config;

import java.util.ArrayList;
import java.util.List;

import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * 事实层配置（前缀 {@code app.claims}）。
 *
 * <p>当前只有一项：{@code pending-identity-families}。
 * 它是 {@code pending_identity} 规则的<b>临时承载</b>——冻结设计明确说明
 * family 状态"尚未进入 DDL 规格"（architecture L327），本阶段禁止新增列/表，
 * 因此用显式配置代替，未来 family 表落地后由 {@code ClaimFamilyIdentityRegistry}
 * 的实现替换，配置项随之废弃。
 */
@ConfigurationProperties(prefix = "app.claims")
public class ClaimProperties {

    /**
     * 身份待定的事实族清单。
     *
     * <p>格式：{@code "cf_xxx"}（该族对所有用户生效）或 {@code "42:cf_xxx"}（仅 userId=42）。
     * 未列出的族视为已确认。
     */
    private List<String> pendingIdentityFamilies = new ArrayList<>();

    public List<String> getPendingIdentityFamilies() {
        return pendingIdentityFamilies;
    }

    public void setPendingIdentityFamilies(List<String> pendingIdentityFamilies) {
        this.pendingIdentityFamilies =
                pendingIdentityFamilies == null ? new ArrayList<>() : new ArrayList<>(pendingIdentityFamilies);
    }
}
