package com.jobpilot.dashboard.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.concurrent.atomic.AtomicLong;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import com.jobpilot.dashboard.repository.DashboardRepository;
import com.jobpilot.dashboard.repository.DashboardRepository.Counts;

/**
 * 工作台统计服务测试（E.11 / E11-1）。
 *
 * <p>覆盖：计数原样透传（服务层不得二次加工口径）、口径标识、空数据全零、
 * 非法 userId 拒绝、按用户取数（不会"传别人的 id 就读到别人的数"——由仓储实现保证，
 * 这里验证服务层不会替换 userId）。
 */
class DashboardServiceTest {

    private static final long USER = 7L;

    /** 记录被查询的 userId，返回预置计数。 */
    static final class FakeRepository implements DashboardRepository {

        final AtomicLong lastUserId = new AtomicLong();

        Counts next = new Counts(0, 0, 0, 0, 0, 0, 0);

        @Override
        public Counts counts(long userId) {
            lastUserId.set(userId);
            return next;
        }
    }

    @Test
    @DisplayName("计数原样透传：服务层不重算、不裁剪、不改写任何一个数字")
    void summary_passesCountsThroughUnchanged() {
        FakeRepository repo = new FakeRepository();
        repo.next = new Counts(12, 9, 2, 5, 3, 21, 4);
        DashboardService service = new DashboardService(repo);

        DashboardService.Summary summary = service.summary(USER);

        assertThat(repo.lastUserId.get()).isEqualTo(USER);
        assertThat(summary.counts()).isEqualTo(new Counts(12, 9, 2, 5, 3, 21, 4));
        assertThat(summary.counts().jobTotal()).isEqualTo(12);
        assertThat(summary.counts().jobActive()).isEqualTo(9);
        assertThat(summary.counts().jobClosed()).isEqualTo(2);
        assertThat(summary.counts().jobMatched()).isEqualTo(5);
        assertThat(summary.counts().jobHighMatch()).isEqualTo(3);
        assertThat(summary.counts().matchTotal()).isEqualTo(21);
        assertThat(summary.counts().applicationDraft()).isEqualTo(4);
    }

    @Test
    @DisplayName("口径标识：高位匹配=最近一次匹配判定 matched（不在前端硬编码业务口径）")
    void summary_exposesHighMatchRule() {
        DashboardService service = new DashboardService(new FakeRepository());

        assertThat(service.summary(USER).highMatchRule())
                .isEqualTo(DashboardService.HIGH_MATCH_RULE)
                .isEqualTo("latest_match_verdict_matched");
    }

    @Test
    @DisplayName("空数据：全部为 0（不是 null、不是 500），页面可显示空态")
    void summary_emptyUserIsAllZero() {
        DashboardService service = new DashboardService(new FakeRepository());

        Counts counts = service.summary(USER).counts();

        assertThat(counts.jobTotal()).isZero();
        assertThat(counts.jobActive()).isZero();
        assertThat(counts.jobClosed()).isZero();
        assertThat(counts.jobMatched()).isZero();
        assertThat(counts.jobHighMatch()).isZero();
        assertThat(counts.matchTotal()).isZero();
        assertThat(counts.applicationDraft()).isZero();
    }

    @Test
    @DisplayName("非法 userId：直接拒绝（0/负数不查库）")
    void summary_rejectsInvalidUserId() {
        FakeRepository repo = new FakeRepository();
        DashboardService service = new DashboardService(repo);

        assertThatThrownBy(() -> service.summary(0L))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> service.summary(-1L))
                .isInstanceOf(IllegalArgumentException.class);
        assertThat(repo.lastUserId.get()).as("非法参数不得触达仓储").isZero();
    }
}
