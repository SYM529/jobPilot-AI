package com.jobpilot.review.domain;

import java.time.Instant;
import java.util.Objects;

/**
 * 人工复核任务（E.20-F）：一条"这份材料的这个版本引用了这条事实的某个版本，需要人看一眼"。
 *
 * <h2>四个 id 各是什么（不得混淆）</h2>
 * <ul>
 *   <li>{@code claimFamilyId}：<b>事实身份</b>（一族事实共享）；</li>
 *   <li>{@code claimId}：<b>事实版本</b>（引用当时定格的那个版本，不是族当前版本）；</li>
 *   <li>{@code applicationId}：被影响的申请；</li>
 *   <li>{@code applicationVersionId}：被影响的<b>材料版本</b>——
 *       <b>不是</b>申请的当前版本，任务只绑定受理时的那一版。</li>
 * </ul>
 *
 * <h2>可变与不可变</h2>
 * <p>任务本身承载"当前状态"（status / note / revision / reviewedAt），会随复核提交而更新；
 * <b>每一次提交都另存一条 {@link ClaimReviewRecord}</b>，历史只追加、不覆盖。
 *
 * <p><b>本阶段持久化状态（如实声明）</b>：复核任务与历史目前只有内存实现，
 * 服务重启即丢失；持久化需要新的表（V19 提案待批准），因此本能力
 * <b>不得</b>在界面上表现为"已永久记录"。
 */
public record ClaimReviewTask(
        long id,
        long userId,
        String claimFamilyId,
        String claimId,
        int claimVersionNo,
        long applicationId,
        long applicationVersionId,
        int materialVersionNo,
        ClaimReviewStatus status,
        String note,
        Long reviewedBy,
        Instant reviewedAt,
        int revision,
        Instant createdAt,
        Instant updatedAt) {

    /** 复核说明的长度上限（与项目其他自由文本输入保持同一量级）。 */
    public static final int MAX_NOTE_LENGTH = 1000;

    public ClaimReviewTask {
        if (id < 0) {
            throw new IllegalArgumentException("id 不能为负");
        }
        if (userId <= 0 || applicationId <= 0 || applicationVersionId <= 0) {
            throw new IllegalArgumentException("userId / applicationId / applicationVersionId 必须为正整数");
        }
        if (claimVersionNo < 1 || materialVersionNo < 1) {
            throw new IllegalArgumentException("claimVersionNo / materialVersionNo 必须从 1 开始");
        }
        requireBusinessId(claimFamilyId, "claimFamilyId");
        requireBusinessId(claimId, "claimId");
        Objects.requireNonNull(status, "status 不能为 null");
        if (note != null && note.length() > MAX_NOTE_LENGTH) {
            throw new IllegalArgumentException("复核说明不得超过 " + MAX_NOTE_LENGTH + " 字");
        }
        if (revision < 0) {
            throw new IllegalArgumentException("revision 不能为负");
        }
        Objects.requireNonNull(createdAt, "createdAt 不能为 null");
        Objects.requireNonNull(updatedAt, "updatedAt 不能为 null");
    }

    /** 同一事实版本 + 同一材料版本即为同一条待复核任务（仓储据此判重）。 */
    public boolean sameTarget(String otherFamilyId, long otherApplicationVersionId) {
        return claimFamilyId.equals(otherFamilyId)
                && applicationVersionId == otherApplicationVersionId;
    }

    /** 生成"已提交一次复核结论"的新任务快照（历史记录由仓储另行追加）。 */
    public ClaimReviewTask withSubmission(
            ClaimReviewStatus newStatus, String newNote, long reviewerId, Instant at) {
        return new ClaimReviewTask(id, userId, claimFamilyId, claimId, claimVersionNo,
                applicationId, applicationVersionId, materialVersionNo,
                newStatus, newNote, reviewerId, at, revision + 1, createdAt, at);
    }

    private static void requireBusinessId(String value, String field) {
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException(field + " 不能为空白");
        }
        if (value.length() > 64) {
            throw new IllegalArgumentException(field + " 长度不得超过 64");
        }
        for (int index = 0; index < value.length(); index++) {
            if (value.charAt(index) > 0x7F) {
                throw new IllegalArgumentException(field + " 只允许 ASCII 字符");
            }
        }
    }
}
