package com.jobpilot.dashboard.service;

import java.util.Objects;

import com.jobpilot.dashboard.repository.DashboardRepository;

/**
 * 工作台统计服务（E.11 / E11-1）。
 *
 * <p><b>职责边界</b>：只做"取数 + 口径声明"，不做聚合计算之外的业务决策。
 * 计数口径固定在 {@link DashboardRepository.Counts} 的 javadoc 里，前端只展示、不改写。
 *
 * <p><b>为什么服务层不再 `count += ...`</b>：口径一旦在服务层二次加工，
 * 就会出现"接口返回一个数、页面显示另一个数"的双份真相；这里原样透传。
 *
 * <p><b>租户</b>：{@code userId} 由 Controller 从认证上下文取得并传入，
 * 本层只做参数合法性校验（幂等、无状态）。
 */
public class DashboardService {

    /** 高位匹配口径标识：前端据此展示说明文案，避免前端硬编码业务口径。 */
    public static final String HIGH_MATCH_RULE = "latest_match_verdict_matched";

    private final DashboardRepository dashboard;

    public DashboardService(DashboardRepository dashboard) {
        this.dashboard = Objects.requireNonNull(dashboard, "dashboard 不能为 null");
    }

    /** 当前用户的聚合计数。 */
    public Summary summary(long userId) {
        if (userId <= 0) {
            throw new IllegalArgumentException("userId 必须为正整数");
        }
        DashboardRepository.Counts counts = dashboard.counts(userId);
        return new Summary(counts, HIGH_MATCH_RULE);
    }

    /**
     * 工作台摘要。
     *
     * @param counts        聚合计数（原样透传）
     * @param highMatchRule 高位匹配口径标识（{@link #HIGH_MATCH_RULE}）
     */
    public record Summary(DashboardRepository.Counts counts, String highMatchRule) {
    }
}
