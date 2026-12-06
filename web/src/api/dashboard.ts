/**
 * 工作台 API 客户端（E.11 / E11-1）。
 *
 * 边界：
 * - 只读聚合，一次拿到全部计数；列表类数据（最近职位/最近匹配）用各自模块的分页接口；
 * - 计数口径由后端固定（`highMatchRule` 是口径标识，不是文案），前端只展示不改写；
 * - 不在前端重新计算任何统计数字。
 */

import { request } from './http'

/** 工作台计数（字段与后端 SummaryView 一一对应）。 */
export interface DashboardSummary {
  jobTotal: number
  jobActive: number
  jobClosed: number
  jobMatched: number
  /** 每个职位"最近一次匹配"的整体判定为 matched 的数量（不使用分数阈值）。 */
  jobHighMatch: number
  matchTotal: number
  /** 草稿状态的申请数（材料待处理）。 */
  applicationDraft: number
  /** 口径标识，如 latest_match_verdict_matched。 */
  highMatchRule: string
}

/** 口径标识 → 中文说明（后端改口径时只需改这里一处文案）。 */
export const highMatchRuleLabels: Record<string, string> = {
  latest_match_verdict_matched: '每个职位最近一次匹配的整体判定为 matched'
}

/** 当前用户的工作台计数。 */
export function getDashboardSummary(): Promise<DashboardSummary> {
  return request<DashboardSummary>({ url: '/dashboard/summary', method: 'get' })
}
