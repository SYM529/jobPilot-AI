import { requestEnvelope } from './http'
import type { ApiResponse, HealthPayload } from './types'

/**
 * 查询后端存活状态（E.2-A2）。
 *
 * 返回完整信封以便界面展示 `requestId`；失败时抛出 {@link ApiError}。
 * 本阶段只调用 `/api/v1/health`（不依赖数据库），不调用 `/ready`。
 */
export function fetchHealth(): Promise<ApiResponse<HealthPayload>> {
  return requestEnvelope<HealthPayload>({
    url: '/health',
    method: 'GET'
  })
}
