package com.jobpilot.application.service;

import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Objects;

import org.springframework.transaction.annotation.Transactional;

import com.jobpilot.application.domain.Application;
import com.jobpilot.application.domain.ApplicationEnums;
import com.jobpilot.application.domain.ApplicationStatus;
import com.jobpilot.application.domain.ApplicationVersion;
import com.jobpilot.application.repository.ApplicationMaterialRepository;
import com.jobpilot.application.repository.ApplicationProgressAuditLog;
import com.jobpilot.application.repository.ApplicationRepository;
import com.jobpilot.approval.domain.Approval;
import com.jobpilot.approval.repository.ApprovalAuditRepository;
import com.jobpilot.approval.repository.ApprovalRepository;
import com.jobpilot.common.api.ApiErrorCode;
import com.jobpilot.common.exception.BusinessException;

/**
 * 求职申请跟踪服务（E.16）：用户报告进展（写）+ 申请活动时间线（只读）。
 *
 * <h2>写入边界（全部有冻结设计依据，不发明业务模型）</h2>
 * <ol>
 *   <li><b>报告已投递</b>（design L387 逐字："用户点'已投递'仅写
 *       completion_source=user_reported + note"）：写 {@code applied_at}
 *       （用户自述时间，禁未来）+ {@code completion_source='user_reported'}
 *       + {@code completion_note}；<b>不改 status</b>——申请进度状态与投递记录
 *       是两个维度（E16-3 四状态区分）；</li>
 *   <li><b>回填终态</b>（设计 §5.1 状态表"谁写入"：completed/failed 为"用户回填"，
 *       withdrawn 为独立终态）：仅允许 completed / failed / withdrawn 三值，
 *       <b>不新增任何状态枚举</b>；completed 附 {@code completion_source='user_reported'}，
 *       failed 记 {@code failure_reason}（设计原文），withdrawn 备注落
 *       {@code completion_note}（无专属列，登记 G-7）；</li>
 *   <li><b>来源铁律</b>：{@code completion_source} 固定由服务端写
 *       {@code user_reported}，请求体不接受来源参数；{@code platform_verified}
 *       只有真实平台验证流程存在时才可写（当前不存在，永不写入）；</li>
 *   <li><b>终态保护</b>：completed / failed / withdrawn 不可再变更（复用 42201）；</li>
 *   <li><b>并发保护</b>：父行锁（N-7 协议）+ 条件 UPDATE（affected=0 → 42201），
 *       不覆盖用户先前的投递记录。</li>
 * </ol>
 *
 * <h2>审计（设计 §5.3"所有状态变更写 action_log"）</h2>
 * <p>通过 {@link ApplicationProgressAuditLog}（{@code entity_type='application'}，
 * 与审批域 {@code entity_type='approval'} 同模式）在同事务内追加审计；
 * {@code summary} 只放状态/来源键值串，不写备注正文。
 *
 * <h2>时间线（只读，全部真实数据）</h2>
 * <p>事件来源：申请创建、材料版本、审批审计条目（真实 at/action/reason）、
 * 用户报告审计。当审计不可用（内存承载重启丢失）但 {@code applications} 真实列
 * 仍有值时，派生补充事件并显式标注 {@code derived=true}——不伪造历史，不把
 * 审计记录误解释成招聘平台事件。
 */
public class ApplicationTrackingService {

    /** 用户备注的应用层上限（completion_note TEXT 列无 schema 上限；防滥用，登记无冻结依据）。 */
    public static final int MAX_NOTE_LENGTH = 2000;

    private final ApplicationRepository applications;

    private final ApplicationMaterialRepository store;

    private final ApprovalRepository approvals;

    private final ApprovalAuditRepository approvalAudit;

    private final ApplicationProgressAuditLog progressAudit;

    private final Clock clock;

    public ApplicationTrackingService(
            ApplicationRepository applications,
            ApplicationMaterialRepository store,
            ApprovalRepository approvals,
            ApprovalAuditRepository approvalAudit,
            ApplicationProgressAuditLog progressAudit,
            Clock clock) {
        this.applications = Objects.requireNonNull(applications, "applications 不能为 null");
        this.store = Objects.requireNonNull(store, "store 不能为 null");
        this.approvals = Objects.requireNonNull(approvals, "approvals 不能为 null");
        this.approvalAudit = Objects.requireNonNull(approvalAudit, "approvalAudit 不能为 null");
        this.progressAudit = Objects.requireNonNull(progressAudit, "progressAudit 不能为 null");
        this.clock = Objects.requireNonNull(clock, "clock 不能为 null");
    }

    // ------------------------------------------------------------------
    // 命令与结果
    // ------------------------------------------------------------------

    /**
     * 报告命令。
     *
     * @param event     {@code delivered / completed / failed / withdrawn}
     * @param appliedAt 用户自述投递时间（仅 delivered；缺省 = 服务端当前时间）
     * @param note      用户备注（completed/withdrawn → completion_note；
     *                  failed → failure_reason ≤512；delivered → completion_note）
     */
    public record ReportCommand(String event, Instant appliedAt, String note) {
    }

    /** 报告结果：变更前后快照（供前端展示 before/after，弥补无历史回放场景）。 */
    public record ReportResult(String event, Application before, Application after, long auditSequence) {
    }

    /**
     * 用户报告进展（统一入口；event 分发）。
     *
     * @throws BusinessException 40409（申请不存在/跨用户）、40001（非法 event /
     *                         时间/备注）、42201（终态保护 / 重复投递 / 并发冲突）
     */
    public ReportResult report(long userId, long applicationId, ReportCommand command) {
        Objects.requireNonNull(command, "command 不能为 null");
        String event = command.event() == null ? "" : command.event().trim();
        return switch (event) {
            case "delivered" -> reportDelivered(userId, applicationId, command);
            case "completed", "failed", "withdrawn" ->
                    reportTerminalOutcome(userId, applicationId, event, command);
            default -> throw new BusinessException(ApiErrorCode.INVALID_ARGUMENT,
                    "event 仅允许 delivered / completed / failed / withdrawn");
        };
    }

    /** 报告已投递：不改 status（设计"仅写 completion_source + note"）。 */
    @Transactional(rollbackFor = Exception.class)
    public ReportResult reportDelivered(long userId, long applicationId, ReportCommand command) {
        Application before = requireApplication(userId, applicationId);
        if (isTerminal(before.status())) {
            throw new BusinessException(ApiErrorCode.BUSINESS_ERROR,
                    "申请已处于终态（completed / failed / withdrawn），不能再记录投递");
        }
        if (before.appliedAt() != null) {
            throw new BusinessException(ApiErrorCode.BUSINESS_ERROR,
                    "该申请已记录投递，不能重复记录（如需更正请联系既有记录的更正流程）");
        }
        Instant appliedAt = command.appliedAt() == null ? clock.instant() : command.appliedAt();
        if (appliedAt.isAfter(clock.instant())) {
            throw new BusinessException(ApiErrorCode.INVALID_ARGUMENT,
                    "投递时间不能晚于当前时间");
        }
        String note = normalizeNote(command.note(), MAX_NOTE_LENGTH, "备注");

        // 父行锁（N-7 协议）：与版本写入、审批同一行、同一顺序
        applications.lockByIdAndUserId(userId, applicationId);
        int affected = applications.markAppliedByUser(userId, applicationId, appliedAt, note);
        if (affected == 0) {
            throw new BusinessException(ApiErrorCode.BUSINESS_ERROR,
                    "申请状态已变化（可能已记录投递或进入终态），请刷新后重试");
        }
        Application after = reload(userId, applicationId);
        long auditSequence = progressAudit.append(userId,
                ApplicationProgressAuditLog.ACTION_DELIVERY_REPORTED, applicationId,
                auditSummary("delivered", before.status(), after.status())).sequence();
        return new ReportResult("delivered", before, after, auditSequence);
    }

    /** 回填终态：completed / failed / withdrawn（列语义见类 javadoc）。 */
    @Transactional(rollbackFor = Exception.class)
    public ReportResult reportTerminalOutcome(
            long userId, long applicationId, String event, ReportCommand command) {
        Application before = requireApplication(userId, applicationId);
        if (isTerminal(before.status())) {
            throw new BusinessException(ApiErrorCode.BUSINESS_ERROR,
                    "申请已处于终态（completed / failed / withdrawn），不能再变更");
        }
        ApplicationStatus target = switch (event) {
            case "completed" -> ApplicationStatus.COMPLETED;
            case "failed" -> ApplicationStatus.FAILED;
            case "withdrawn" -> ApplicationStatus.WITHDRAWN;
            default -> throw new BusinessException(ApiErrorCode.INVALID_ARGUMENT,
                    "event 仅允许 delivered / completed / failed / withdrawn");
        };
        ApplicationEnums.CompletionSource completionSource =
                target == ApplicationStatus.COMPLETED
                        ? ApplicationEnums.CompletionSource.USER_REPORTED
                        : null;
        String completionNote;
        String failureReason;
        if (target == ApplicationStatus.FAILED) {
            failureReason = normalizeNote(command.note(),
                    Application.MAX_FAILURE_REASON_LENGTH, "失败原因");
            completionNote = null;
        } else {
            completionNote = normalizeNote(command.note(), MAX_NOTE_LENGTH, "备注");
            failureReason = null;
        }

        applications.lockByIdAndUserId(userId, applicationId);
        int affected = applications.reportTerminalOutcomeByUser(userId, applicationId,
                target, completionSource, completionNote, failureReason);
        if (affected == 0) {
            throw new BusinessException(ApiErrorCode.BUSINESS_ERROR,
                    "申请状态已变化（可能已进入终态），请刷新后重试");
        }
        Application after = reload(userId, applicationId);
        long auditSequence = progressAudit.append(userId,
                ApplicationProgressAuditLog.ACTION_OUTCOME_REPORTED, applicationId,
                auditSummary(event, before.status(), after.status())).sequence();
        return new ReportResult(event, before, after, auditSequence);
    }

    // ------------------------------------------------------------------
    // 时间线（只读）
    // ------------------------------------------------------------------

    /**
     * 申请活动时间线（升序）。
     *
     * @param derived true = 该事件由 {@code applications} 真实当前值派生
     *               （进展审计为内存承载、重启丢失时的补充展示，如实标注），
     *                false = 直接来自审计/系统记录
     */
    public record TimelineEvent(
            String time, String type, String label, String detail,
            String source, Long approvalId, boolean derived) {
    }

    public List<TimelineEvent> timeline(long userId, long applicationId) {
        Application application = requireApplication(userId, applicationId);
        List<TimelineEvent> events = new ArrayList<>();

        // ① 申请创建（真实 createdAt / source）
        events.add(new TimelineEvent(application.createdAt().toString(),
                "application_created", "申请创建",
                "来源 " + application.source().dbValue(), "system", null, false));

        // ② 材料版本（真实版本记录）
        for (ApplicationVersion version : store.findVersions(userId, applicationId)) {
            events.add(new TimelineEvent(version.createdAt().toString(),
                    "material_version",
                    "材料版本 v" + version.versionNo()
                            + "（" + version.kind().dbValue() + "）",
                    "原因 " + version.cause().dbValue()
                            + (version.generator() == null ? "" : " · generator " + version.generator()),
                    "system", null, false));
        }

        // ③ 审批事件（真实审计条目：at / action / reason）
        for (Approval approval : approvals.findByUserId(userId)) {
            if (approval.applicationId() != applicationId) {
                continue;
            }
            for (ApprovalAuditRepository.Entry entry
                    : approvalAudit.forApproval(userId, approval.id())) {
                events.add(new TimelineEvent(entry.at().toString(),
                        "approval_audit",
                        approvalAuditLabel(entry.action()),
                        "审批 #" + approval.id() + " · 材料版本 v" + approval.versionNo()
                                + (entry.reason() == null || entry.reason().isBlank()
                                        ? "" : " · " + entry.reason()),
                        "system", approval.id(), false));
            }
        }

        // ④ 用户报告事件（进展审计；user_reported 来源）
        List<ApplicationProgressAuditLog.Entry> progressEntries =
                progressAudit.forApplication(userId, applicationId);
        for (ApplicationProgressAuditLog.Entry entry : progressEntries) {
            events.add(new TimelineEvent(entry.at().toString(),
                    "progress_reported",
                    progressAuditLabel(entry.action()),
                    entry.summary(), "user_reported", null, false));
        }

        // ⑤ 审计不可用时的派生事件（真实列值 + 真实时间；显式标注 derived）
        boolean hasDeliveryAudit = progressEntries.stream()
                .anyMatch(entry -> ApplicationProgressAuditLog.ACTION_DELIVERY_REPORTED
                        .equals(entry.action()));
        if (application.appliedAt() != null && !hasDeliveryAudit) {
            events.add(new TimelineEvent(application.appliedAt().toString(),
                    "progress_reported", "用户报告已投递（自述）",
                    "自述，未经平台验证（user_reported）"
                            + noteSuffix(application.completionNote())
                            + "；进展审计不可用，此事件由申请当前记录派生",
                    "user_reported", null, true));
        }
        boolean hasOutcomeAudit = progressEntries.stream()
                .anyMatch(entry -> ApplicationProgressAuditLog.ACTION_OUTCOME_REPORTED
                        .equals(entry.action()));
        if (isTerminal(application.status()) && !hasOutcomeAudit) {
            events.add(new TimelineEvent(application.updatedAt().toString(),
                    "progress_reported", outcomeLabel(application),
                    "自述（user_reported）；进展审计不可用，此事件由申请当前记录派生"
                            + failureSuffix(application),
                    "user_reported", null, true));
        }

        events.sort(Comparator.comparing(event -> Instant.parse(event.time())));
        return List.copyOf(events);
    }

    // ------------------------------------------------------------------
    // 私有辅助
    // ------------------------------------------------------------------

    private Application requireApplication(long userId, long applicationId) {
        return applications.findByIdAndUserId(applicationId, userId)
                .orElseThrow(() -> new BusinessException(ApiErrorCode.APPLICATION_NOT_FOUND, null));
    }

    private Application reload(long userId, long applicationId) {
        return applications.findByIdAndUserId(applicationId, userId)
                .orElseThrow(() -> new IllegalStateException("条件更新成功后回读失败"));
    }

    static boolean isTerminal(ApplicationStatus status) {
        return status == ApplicationStatus.COMPLETED
                || status == ApplicationStatus.FAILED
                || status == ApplicationStatus.WITHDRAWN;
    }

    private String normalizeNote(String note, int max, String field) {
        if (note == null) {
            return null;
        }
        String trimmed = note.trim();
        if (trimmed.isEmpty()) {
            return null;
        }
        if (trimmed.length() > max) {
            throw new BusinessException(ApiErrorCode.INVALID_ARGUMENT,
                    field + "不得超过 " + max + " 字符");
        }
        return trimmed;
    }

    private String auditSummary(String event, ApplicationStatus before, ApplicationStatus after) {
        return "event=" + event
                + ";status=" + before.dbValue() + "->" + after.dbValue()
                + ";source=user_reported";
    }

    private String noteSuffix(String note) {
        return note == null ? "" : " · 备注：" + note;
    }

    private String failureSuffix(Application application) {
        return application.failureReason() == null
                ? "" : " · 失败原因：" + application.failureReason();
    }

    private String approvalAuditLabel(String action) {
        return switch (action) {
            case ApprovalAuditRepository.ACTION_APPROVAL_REQUEST -> "材料批准";
            case ApprovalAuditRepository.ACTION_APPROVAL_VOID -> "审批作废/撤销";
            case ApprovalAuditRepository.ACTION_APPROVAL_CONSUME -> "审批消费";
            case ApprovalAuditRepository.ACTION_APPROVAL_REJECT -> "审批操作被拒绝";
            case ApprovalAuditRepository.ACTION_APPROVAL_REAPPROVAL_REJECTED ->
                    "重新批准已终结版本被拒绝";
            default -> "审批事件：" + action;
        };
    }

    private String progressAuditLabel(String action) {
        if (ApplicationProgressAuditLog.ACTION_DELIVERY_REPORTED.equals(action)) {
            return "用户报告已投递（自述）";
        }
        if (ApplicationProgressAuditLog.ACTION_OUTCOME_REPORTED.equals(action)) {
            return "用户报告申请结果（自述）";
        }
        return "用户记录：" + action;
    }

    private String outcomeLabel(Application application) {
        return switch (application.status()) {
            case COMPLETED -> "用户报告完成（自述）";
            case FAILED -> "用户报告失败（自述）";
            case WITHDRAWN -> "用户撤回（自述）";
            default -> "状态 " + application.status().dbValue();
        };
    }
}
