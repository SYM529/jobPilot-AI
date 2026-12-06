/**
 * 后端统一响应结构的 TypeScript 映射（E.2-A2）。
 *
 * 与 `com.jobpilot.common.api.ApiResponse` 保持字段一一对应；
 * 改动该结构必须同时改两端，否则前端会在运行时把"结构不符"当成业务错误。
 */
export interface ApiResponse<T = unknown> {
  /** 业务码：0 表示成功；非 0 为业务失败（不是 HTTP 状态码）。 */
  code: number
  /** 面向用户的简短说明。 */
  message: string
  /** 业务数据；**失败时为 null**，唯一例外是参数校验失败（HTTP 400）时为 `FieldErrorPayload`。 */
  data: T | null
  /** 响应生成时刻，UTC ISO-8601，以 `Z` 结尾（单位毫秒）。 */
  timestamp: string
  /** 本次请求的追踪 ID。 */
  requestId: string
}

/** 字段级校验失败明细（对应后端 `FieldViolation`）。 */
export interface FieldViolation {
  field: string
  reason: string
}

/**
 * 参数校验失败时的 `data` 载荷（对应后端 `FieldErrorPayload`）。
 *
 * 注意是**对象包一层 `errors`**，不是裸数组：
 * `api-convention.md` §2.4 留了扩展兄弟字段（如 `retryAfter`）的余地。
 */
export interface FieldErrorPayload {
  errors: FieldViolation[]
}

/** `/api/v1/health` 的 data 载荷。 */
export interface HealthPayload {
  status: string
  service: string
  time: string
}
