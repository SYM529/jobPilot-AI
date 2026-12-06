package com.jobpilot.review.domain;

import java.time.Instant;
import java.util.Objects;

/**
 * 一条复核提交记录（E.20-F / E.20-F-S）：<b>只追加、不覆盖</b>。
 *
 * <p>同一任务可以多次提交（例如先标"需更新"，材料处理好后再标"已复核"），
 * 每次提交产生一条新记录，时间与说明原样保留；任务的当前状态由最后一条记录决定，
 * 但<b>历史记录永不改写</b>。
 *
 * <p><b>revision（E.20-F-S 新增）</b>：本条记录对应的任务版本号，等于提交成功后
 * 任务的 revision（= 提交前 revision + 1）。首次成功提交为 1，严格递增；
 * 由服务层从任务的当前 revision 推导，<b>不接受调用方任意指定</b>，
 * 也不允许 0 或负数——非法值直接拒绝，不做静默修正。
 * 同一任务的 revision 与记录一一对应（未来库级 UNIQUE(task_id, revision) 兜底）。
 *
 * @param status     本次提交给出的结论（只有 reviewed / needs_update 两种，pending 不是结论）
 * @param revision   对应任务成功更新后的版本号（≥1，服务层推导）
 * @param reviewedBy 提交人（当前登录用户；服务端写入，不接受客户端传入）
 */
public record ClaimReviewRecord(
        long id,
        long taskId,
        long userId,
        ClaimReviewStatus status,
        int revision,
        String note,
        long reviewedBy,
        Instant createdAt) {

    public ClaimReviewRecord {
        if (taskId <= 0 || userId <= 0 || reviewedBy <= 0) {
            throw new IllegalArgumentException("taskId / userId / reviewedBy 必须为正整数");
        }
        Objects.requireNonNull(status, "status 不能为 null");
        if (status == ClaimReviewStatus.PENDING) {
            throw new IllegalArgumentException("pending 不是复核结论，不能作为提交记录");
        }
        if (revision < 1) {
            throw new IllegalArgumentException("revision 必须从 1 开始（首次成功提交为 1）");
        }
        if (note != null && note.length() > ClaimReviewTask.MAX_NOTE_LENGTH) {
            throw new IllegalArgumentException(
                    "复核说明不得超过 " + ClaimReviewTask.MAX_NOTE_LENGTH + " 字");
        }
        Objects.requireNonNull(createdAt, "createdAt 不能为 null");
    }
}
