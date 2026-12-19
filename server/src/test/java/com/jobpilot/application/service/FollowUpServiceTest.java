package com.jobpilot.application.service;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import com.jobpilot.application.domain.Application;
import com.jobpilot.application.domain.ApplicationEnums;
import com.jobpilot.application.domain.ApplicationStatus;
import com.jobpilot.job.domain.Job;
import com.jobpilot.job.domain.JobLifecycleStatus;

/**
 * 跟进提醒 + 复盘测试：规则派生、真实字段、不臆造进度。
 */
class FollowUpServiceTest {

    private static final Instant NOW = Instant.parse("2026-12-19T00:00:00Z");

    private static Application app(long id, long jobId, ApplicationStatus status,
            Instant updatedAt, Instant appliedAt) {
        return new Application(id, 7L, jobId, null, status, appliedAt,
                ApplicationEnums.Source.MANUAL, null, null, null, null,
                updatedAt, updatedAt, null);
    }

    private static Job job(long id, String title, String company) {
        return new Job(id, 7L, "manual", null, null, "k".repeat(64), title, company,
                company, "重庆", null, "JD", null, JobLifecycleStatus.ACTIVE,
                NOW, NOW, null, NOW, NOW, null);
    }

    @Test
    @DisplayName("提醒规则：user_action_required 优先；非终态超 7 天未更新提醒；终态/新更新不提醒")
    void remindersByRule() {
        List<Application> apps = List.of(
                app(1, 10, ApplicationStatus.APPROVED, NOW.minus(Duration.ofDays(10)), NOW.minus(Duration.ofDays(10))),
                app(2, 11, ApplicationStatus.USER_ACTION_REQUIRED, NOW.minus(Duration.ofDays(1)), null),
                app(3, 12, ApplicationStatus.COMPLETED, NOW.minus(Duration.ofDays(30)), NOW.minus(Duration.ofDays(31))),
                app(4, 13, ApplicationStatus.DRAFTED, NOW.minus(Duration.ofDays(2)), null),
                app(5, 14, ApplicationStatus.FAILED, NOW.minus(Duration.ofDays(20)), null),
                app(6, 15, ApplicationStatus.WITHDRAWN, NOW.minus(Duration.ofDays(20)), null));
        Map<Long, Job> jobs = Map.of(
                10L, job(10, "高级 Java 后端工程师", "云启科技"),
                11L, job(11, "数据工程师", "蓝湖网络"));

        FollowUpService.Review review = FollowUpService.build(
                apps, jobs, NOW, Duration.ofDays(7));

        assertThat(review.totalApplications()).isEqualTo(6);
        assertThat(review.activeCount()).isEqualTo(3);
        assertThat(review.completedCount()).isEqualTo(1);
        assertThat(review.failedCount()).isEqualTo(1);
        assertThat(review.withdrawnCount()).isEqualTo(1);
        assertThat(review.reminderCount()).isEqualTo(2);

        // 行动项优先于 stale
        var first = review.reminders().get(0);
        assertThat(first.applicationId()).isEqualTo(2);
        assertThat(first.kind()).isEqualTo("action_required");
        assertThat(first.jobTitle()).isEqualTo("数据工程师");
        assertThat(first.company()).isEqualTo("蓝湖网络");
        assertThat(first.suggestion()).contains("需要你处理");

        var second = review.reminders().get(1);
        assertThat(second.applicationId()).isEqualTo(1);
        assertThat(second.kind()).isEqualTo("stale");
        assertThat(second.daysSinceUpdate()).isEqualTo(10);
        assertThat(second.suggestion()).contains("10 天未更新");
        assertThat(second.appliedAt()).isNotNull();

        assertThat(review.byStatus())
                .containsEntry("approved", 1)
                .containsEntry("user_action_required", 1)
                .containsEntry("completed", 1)
                .containsEntry("drafted", 1)
                .containsEntry("failed", 1)
                .containsEntry("withdrawn", 1);
    }

    @Test
    @DisplayName("边界：恰好 7 天算 stale；6 天不算；阈值可配")
    void staleBoundary() {
        List<Application> apps = List.of(
                app(1, 10, ApplicationStatus.REVIEWED, NOW.minus(Duration.ofDays(7)), null),
                app(2, 11, ApplicationStatus.REVIEWED, NOW.minus(Duration.ofDays(6)), null));

        FollowUpService.Review review = FollowUpService.build(apps, Map.of(), NOW, Duration.ofDays(7));
        assertThat(review.reminderCount()).isEqualTo(1);
        assertThat(review.reminders().get(0).applicationId()).isEqualTo(1);
        // 取不到 Job 时如实为 null（前端回退显示 #jobId），不编造名称
        assertThat(review.reminders().get(0).jobTitle()).isNull();
    }

    @Test
    @DisplayName("空列表：0 申请、0 提醒、notice 说明规则派生")
    void empty() {
        FollowUpService.Review review = FollowUpService.build(List.of(), Map.of(), NOW, Duration.ofDays(7));
        assertThat(review.totalApplications()).isZero();
        assertThat(review.reminderCount()).isZero();
        assertThat(review.byStatus()).isEmpty();
        assertThat(review.notice()).contains("规则");
    }
}
