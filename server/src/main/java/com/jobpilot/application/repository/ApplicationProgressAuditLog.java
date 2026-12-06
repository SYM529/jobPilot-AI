package com.jobpilot.application.repository;

import java.time.Instant;
import java.util.List;

/**
 * 申请进展审计端口（E.16；写 {@code action_logs}，{@code entity_type='application'}）。
 *
 * <h2>为什么不是复用 {@code ClaimAuditLog} / {@code ApprovalAuditRepository}</h2>
 * <p>{@code action_logs} 的列是通用的（action / entity_type / entity_id /
 * before_json / after_json / created_at），但两个既有端口各自绑定专属
 * {@code entity_type}（claim / approval），动作名与读取口径互不通用。
 * 设计（phase-d-mvp-roadmap L95）明确预期"复用 S2 的 action_logs 做审计增强
 * （……投递记录 / completion_source）"，审批域已有第二实例先例
 * （{@code entity_type='approval'}），本端口按同一模式增加
 * {@code entity_type='application'}。<b>不触碰冻结 DDL</b>：
 * 列、索引（{@code idx_entity(entity_type, entity_id)}）全部沿用既有定义。
 *
 * <h2>只追加、不修改、不删除</h2>
 * <p>与两个既有审计端口一致：只有 INSERT 与 SELECT。审计的价值在于
 * "记录真实发生过什么"，可改写就不叫审计。
 *
 * <h2>不写敏感正文</h2>
 * <p>{@code summary} 只放状态与来源的稳定键值串
 * （{@code status=old->new;source=user_reported}），<b>不写</b>用户备注正文、
 * 简历内容、令牌或密钥——备注本身保存在 {@code applications} 既有列中，
 * 审计表不为"方便排查"复制一份。
 */
public interface ApplicationProgressAuditLog {

    /** 用户报告已投递（E16-4：applied_at + completion_source=user_reported）。 */
    String ACTION_DELIVERY_REPORTED = "application_delivery_reported";

    /** 用户回填终态（completed / failed / withdrawn；设计 §5.1"用户回填"）。 */
    String ACTION_OUTCOME_REPORTED = "application_outcome_reported";

    /** {@code action_logs.entity_type} 取值（VARCHAR(32)，本值 11 字符）。 */
    String ENTITY_APPLICATION = "application";

    /**
     * 单条审计记录。
     *
     * @param sequence JDBC 实现 = {@code action_logs.id}；内存实现 = 进程内递增序号
     * @param summary  状态/来源键值串（不含备注正文）
     */
    record Entry(
            long sequence,
            long userId,
            String action,
            String entityType,
            long entityId,
            Instant at,
            String summary) {
    }

    /**
     * 追加一条申请进展审计。
     *
     * @param summary 形如 {@code "event=delivered;status=drafted->drafted;source=user_reported"}
     *                的稳定键值串（分号分隔；不含用户备注正文）
     */
    Entry append(long userId, String action, long applicationId, String summary);

    /** 某用户全部申请进展审计（追加序）。 */
    List<Entry> forUser(long userId);

    /** 某申请的全部进展审计（追加序；跨用户返回空，不泄露存在性）。 */
    List<Entry> forApplication(long userId, long applicationId);
}
