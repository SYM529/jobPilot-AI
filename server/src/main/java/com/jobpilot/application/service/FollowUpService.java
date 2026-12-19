package com.jobpilot.application.service;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import com.jobpilot.application.domain.Application;
import com.jobpilot.application.domain.ApplicationStatus;
import com.jobpilot.application.repository.ApplicationRepository;
import com.jobpilot.job.domain.Job;
import com.jobpilot.job.repository.JobRepository;

/**
 * 投递跟进提醒 + 结果复盘（P1-5）：只读派生，不写任何状态。
 *
 * <p><b>确定性规则</b>（全部来自已有真实字段，不臆造进度）：
 * <ul>
 *   <li>{@code user_action_required} → 立即提醒（行动项）；</li>
 *   <li>非终态（drafted/reviewed/approved/user_action_required）且最近更新距今
 *       超过 {@link #STALE_DAYS} 天 → "超期未更新"提醒；</li>
 *   <li>终态：completed / failed / withdrawn 计入复盘统计，不再提醒。</li>
 * </ul>
 * 复盘 = 按状态汇总计数（真实枚举），不预测结果、不代替跟进动作。
 */
public class FollowUpService {

    /** 超过该天数未更新视为需要跟进。 */
    public static final int STALE_DAYS = 7;

    private final ApplicationRepository applications;
    private final JobRepository jobs;
    private final Clock clock;

    public FollowUpService(ApplicationRepository applications, JobRepository jobs, Clock clock) {
        this.applications = applications;
        this.jobs = jobs;
        this.clock = clock;
    }

    /** 单条跟进提醒。{@code kind}: action_required | stale。 */
    public record Reminder(
            long applicationId,
            long jobId,
            String jobTitle,
            String company,
            String status,
            String appliedAt,
            String updatedAt,
            long daysSinceUpdate,
            String kind,
            String suggestion) {
    }

    /** 跟进与复盘结果（只读）。 */
    public record Review(
            int totalApplications,
            Map<String, Integer> byStatus,
            int activeCount,
            int completedCount,
            int failedCount,
            int withdrawnCount,
            int reminderCount,
            List<Reminder> reminders,
            String generatedAt,
            String notice) {
    }

    /** 读取当前用户全部申请与对应职位，生成跟进提醒 + 复盘。 */
    public Review review(long userId) {
        List<Application> all = loadAll(userId);
        Map<Long, Job> jobById = new LinkedHashMap<>();
        for (Application app : all) {
            if (!jobById.containsKey(app.jobId())) {
                jobById.put(app.jobId(), jobs.findByIdAndUserId(app.jobId(), userId).orElse(null));
            }
        }
        return build(all, jobById, clock.instant(), Duration.ofDays(STALE_DAYS));
    }

    private List<Application> loadAll(long userId) {
        List<Application> all = new ArrayList<>();
        for (int page = 1; page <= 1000; page++) {
            ApplicationRepository.Page result = applications.findByUserId(
                    userId, new ApplicationRepository.Query(null, page, 100));
            all.addAll(result.items());
            if (result.items().isEmpty() || all.size() >= result.total()) {
                break;
            }
        }
        return all;
    }

    /** 纯函数：由已加载数据构造提醒与复盘（便于单测）。 */
    public static Review build(
            List<Application> all, Map<Long, Job> jobById, Instant now, Duration staleThreshold) {
        Map<String, Integer> byStatus = new LinkedHashMap<>();
        int active = 0;
        int completed = 0;
        int failed = 0;
        int withdrawn = 0;
        List<Reminder> actionRequired = new ArrayList<>();
        List<Reminder> stale = new ArrayList<>();

        for (Application app : all) {
            String status = app.status().dbValue();
            byStatus.merge(status, 1, Integer::sum);
            boolean terminal = app.status() == ApplicationStatus.COMPLETED
                    || app.status() == ApplicationStatus.FAILED
                    || app.status() == ApplicationStatus.WITHDRAWN;
            switch (app.status()) {
                case COMPLETED -> completed++;
                case FAILED -> failed++;
                case WITHDRAWN -> withdrawn++;
                default -> active++;
            }

            Job job = jobById.get(app.jobId());
            String title = job == null ? null : job.title();
            String company = job == null ? null : job.company();
            Instant updated = app.updatedAt() != null ? app.updatedAt() : app.createdAt();
            long days = updated == null ? 0 : Math.max(0, Duration.between(updated, now).toDays());
            Reminder base = new Reminder(
                    app.id(), app.jobId(), title, company, status,
                    app.appliedAt() == null ? null : app.appliedAt().toString(),
                    app.updatedAt() == null ? null : app.updatedAt().toString(),
                    days, "", "");

            if (app.status() == ApplicationStatus.USER_ACTION_REQUIRED) {
                actionRequired.add(new Reminder(
                        base.applicationId(), base.jobId(), base.jobTitle(), base.company(),
                        base.status(), base.appliedAt(), base.updatedAt(), days,
                        "action_required", "状态为「需要你处理」：请进入申请详情处理待办。"));
            } else if (!terminal && days >= staleThreshold.toDays()) {
                stale.add(new Reminder(
                        base.applicationId(), base.jobId(), base.jobTitle(), base.company(),
                        base.status(), base.appliedAt(), base.updatedAt(), days,
                        "stale", "已 " + days + " 天未更新：可回到详情页记录最新进展或主动跟进。"));
            }
        }

        actionRequired.sort(Comparator.comparingLong(Reminder::daysSinceUpdate).reversed());
        stale.sort(Comparator.comparingLong(Reminder::daysSinceUpdate).reversed());
        List<Reminder> reminders = new ArrayList<>(actionRequired);
        reminders.addAll(stale);

        return new Review(
                all.size(), byStatus, active, completed, failed, withdrawn,
                reminders.size(), List.copyOf(reminders), now.toString(),
                "提醒由规则基于申请状态与最近更新时间派生，不是外部消息推送；"
                        + "记录进展请到申请详情页（用户自述，user_reported）。");
    }
}
