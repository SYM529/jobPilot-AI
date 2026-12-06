package com.jobpilot.auth.session;

import java.util.Objects;

/**
 * 轮换结果（E.2-C2-b）。
 *
 * <p><b>安全边界</b>：{@code newRefreshToken} 只在 {@code ROTATED} 时有值，且仅允许
 * 在内存中流向 HTTP 层（写 HttpOnly cookie）；本类自定义 {@code toString}，
 * <b>明文令牌不进日志、不进异常消息</b>。
 *
 * <p>HTTP 语义映射属端点层职责（端点未注册，见 {@code E.2-C2-a-unimplemented-boundaries.md}），
 * 本类只承载分类与数据。
 */
public record RotationOutcome(
        RefreshClassification classification,
        Long userId,
        String familyId,
        String newRefreshToken,
        Long newSessionId,
        Integer newTokenVersion) {

    public RotationOutcome {
        Objects.requireNonNull(classification, "classification 不能为 null");
        if (classification == RefreshClassification.ROTATED) {
            Objects.requireNonNull(userId, "ROTATED 必须携带 userId");
            Objects.requireNonNull(familyId, "ROTATED 必须携带 familyId");
            Objects.requireNonNull(newRefreshToken, "ROTATED 必须携带新令牌");
            Objects.requireNonNull(newSessionId, "ROTATED 必须携带新会话 id");
            Objects.requireNonNull(newTokenVersion, "ROTATED 必须携带新版本号");
        }
    }

    public static RotationOutcome rotated(
            long userId, String familyId, String newRefreshToken, long newSessionId, int newTokenVersion) {
        return new RotationOutcome(RefreshClassification.ROTATED, userId, familyId,
                newRefreshToken, newSessionId, newTokenVersion);
    }

    public static RotationOutcome invalid() {
        return new RotationOutcome(RefreshClassification.TOKEN_INVALID, null, null, null, null, null);
    }

    public static RotationOutcome concurrent(UserSession session) {
        return new RotationOutcome(RefreshClassification.CONCURRENT_REFRESH,
                session.userId(), session.familyId(), null, null, null);
    }

    public static RotationOutcome reused(UserSession session) {
        return new RotationOutcome(RefreshClassification.TOKEN_REUSED,
                session.userId(), session.familyId(), null, null, null);
    }

    public static RotationOutcome expired(UserSession session) {
        return new RotationOutcome(RefreshClassification.TOKEN_EXPIRED,
                session.userId(), session.familyId(), null, null, null);
    }

    public static RotationOutcome revoked(UserSession session) {
        return new RotationOutcome(RefreshClassification.TOKEN_REVOKED,
                session.userId(), session.familyId(), null, null, null);
    }

    public static RotationOutcome accountDisabled(UserSession session) {
        return new RotationOutcome(RefreshClassification.ACCOUNT_DISABLED,
                session.userId(), session.familyId(), null, null, null);
    }

    @Override
    public String toString() {
        // 明文令牌永不输出
        return "RotationOutcome{classification=" + classification
                + ", userId=" + userId + ", family=" + familyId
                + ", newSessionId=" + newSessionId
                + ", newTokenVersion=" + newTokenVersion
                + ", newRefreshToken=" + (newRefreshToken == null ? "null" : "<withheld>") + "}";
    }
}
