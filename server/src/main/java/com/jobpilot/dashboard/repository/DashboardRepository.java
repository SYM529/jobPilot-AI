package com.jobpilot.dashboard.repository;

/**
 * 工作台统计仓储（E.11 / E11-1）。
 *
 * <p><b>只读聚合</b>：本端口只提供计数，不写任何表；所有查询强制带 {@code userId}，
 * 不存在"全局统计"入口——工作台只能看到自己的数据。
 *
 * <p><b>为什么单独一个端口而不是复用各模块仓储</b>：
 * 工作台需要"跨模块的计数"（职位 / 匹配 / 申请），逐个模块调用会退化成 N 次查询拼装，
 * 且无法表达"最新一次匹配判定为 matched 的职位数"这类跨表统计；
 * 这里用一次聚合把口径固定在服务端，避免前端各自拼装出不同数字。
 *
 * <p><b>口径说明（不得由前端改写）</b>：
 * <ul>
 *   <li>{@code jobMatched}：至少有一条匹配记录的<b>职位数</b>（去重，不是匹配次数）；</li>
 *   <li>{@code jobHighMatch}：<b>每个职位最新一次匹配</b>的整体判定为
 *       {@code matched} 的职位数——不引入任何分数阈值（项目未裁决"高匹配分数线"，
 *       自行定义阈值会制造一个没有依据的业务规则）；</li>
 *   <li>{@code applicationDraft}：状态为 {@code drafted} 的申请数，
 *       即"材料已生成/待处理、尚未推进"的数量。</li>
 * </ul>
 */
public interface DashboardRepository {

    /** 当前用户的聚合计数（一次取齐，避免多次往返）。 */
    Counts counts(long userId);

    /**
     * 聚合结果。
     *
     * @param jobTotal        职位总数（未软删除）
     * @param jobActive       进行中职位数（lifecycle_status = active）
     * @param jobClosed       已关闭职位数（lifecycle_status = closed）
     * @param jobMatched      至少有一条匹配记录的职位数（去重）
     * @param jobHighMatch    最新一次匹配判定为 matched 的职位数
     * @param matchTotal      匹配记录总数
     * @param applicationDraft 草稿状态申请数
     */
    record Counts(
            long jobTotal,
            long jobActive,
            long jobClosed,
            long jobMatched,
            long jobHighMatch,
            long matchTotal,
            long applicationDraft) {
    }
}
