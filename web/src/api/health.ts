import { requestEnvelope } from './http'
import type { ApiResponse, HealthPayload } from './types'

/**
 * 查询后端存活状态（E.2-A2）。
 *
 * 返回完整信封以便界面展示 `requestId`；失败时抛出 {@link ApiError}。
 * 只调用 `/api/v1/health`（不依赖数据库），不代替就绪检查。
 */
export function fetchHealth(): Promise<ApiResponse<HealthPayload>> {
  return requestEnvelope<HealthPayload>({
    url: '/health',
    method: 'GET'
  })
}

/** 单个依赖的就绪检查结果。 */
export interface ReadinessCheck {
  name: string
  status: string
  detail: string | null
}

/** `/api/v1/ready` 的 data 载荷（仅在全部依赖 UP、HTTP 200 时返回）。 */
export interface ReadinessPayload {
  status: string
  checkedAt: string
  checks: ReadinessCheck[]
}

/**
 * 查询后端就绪状态。
 *
 * 数据库与 AI 服务均可用时返回 200 READY；任一不可用时后端返回 503，
 * 此处抛出 {@link ApiError}，页面按失败展示，不把 503 当成 READY。
 */
export function fetchReadiness(): Promise<ApiResponse<ReadinessPayload>> {
  return requestEnvelope<ReadinessPayload>({
    url: '/ready',
    method: 'GET'
  })
}
