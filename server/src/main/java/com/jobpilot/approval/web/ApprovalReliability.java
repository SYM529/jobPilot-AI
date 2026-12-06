package com.jobpilot.approval.web;

import java.util.Objects;

import com.jobpilot.config.PersistenceProperties;

/**
 * 审批可靠性标注（随 {@code app.persistence.mode} 变化，E.7-E / 本轮 JDBC 化）。
 *
 * <p>两个取值分支必须如实反映实际存储：
 * <ul>
 *   <li>{@code memory}：审批与审计只在进程内存，重启丢失——{@code in_memory / false}；</li>
 *   <li>{@code jdbc}：审批与审计写入 {@code approvals} / {@code action_logs}，
 *       重启后仍保留——{@code database / true}。</li>
 * </ul>
 * 无论哪种模式，<b>批准都不等于已投递</b>：本系统没有投递/发送能力。
 */
public record ApprovalReliability(String persistence, boolean reliable, String notice) {

    public static final String PERSISTENCE_IN_MEMORY = "in_memory";

    public static final String PERSISTENCE_DATABASE = "database";

    private static final String MEMORY_NOTICE =
            "审批记录当前保存在服务内存中，服务重启后丢失；本审批仅用于流程验证，"
                    + "不能作为真实投递的可靠依据。批准不等于已投递。";

    private static final String DATABASE_NOTICE =
            "审批记录与审计已持久化到数据库，服务重启后仍保留；批准不等于已投递，"
                    + "本系统不具备投递/发送能力。";

    public ApprovalReliability {
        Objects.requireNonNull(persistence, "persistence 不能为 null");
        Objects.requireNonNull(notice, "notice 不能为 null");
    }

    /** 按存储模式返回对应的可靠性标注。 */
    public static ApprovalReliability forMode(String mode) {
        if (PersistenceProperties.MODE_JDBC.equals(mode)) {
            return new ApprovalReliability(PERSISTENCE_DATABASE, true, DATABASE_NOTICE);
        }
        return new ApprovalReliability(PERSISTENCE_IN_MEMORY, false, MEMORY_NOTICE);
    }

    public static ApprovalReliability forJdbc(boolean jdbc) {
        return forMode(jdbc ? PersistenceProperties.MODE_JDBC : PersistenceProperties.MODE_MEMORY);
    }
}
