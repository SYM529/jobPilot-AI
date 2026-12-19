import type { FieldViolation } from './types'

/**
 * 前端统一错误类型（E.2-A2）。
 *
 * 把三类失败收敛到同一形状，便于界面统一展示与上报：
 * - `network` / `timeout`：没有拿到响应；
 * - `http`：拿到响应但状态码非 2xx；
 * - `business`：HTTP 2xx 但后端业务码非 0；
 * - `unexpected`：响应结构不符合约定或未知异常。
 *
 * `requestId` 一律保留，用于把用户看到的报错与服务端日志对上。
 */
export type ApiErrorKind = 'network' | 'timeout' | 'http' | 'business' | 'unexpected'

export interface ApiErrorInit {
  kind: ApiErrorKind
  message: string
  code?: number | null
  httpStatus?: number | null
  requestId?: string | null
  details?: FieldViolation[] | null
  cause?: unknown
}

export class ApiError extends Error {
  readonly kind: ApiErrorKind
  readonly code: number | null
  readonly httpStatus: number | null
  readonly requestId: string | null
  readonly details: FieldViolation[] | null

  constructor(init: ApiErrorInit) {
    super(init.message)
    this.name = 'ApiError'
    this.kind = init.kind
    this.code = init.code ?? null
    this.httpStatus = init.httpStatus ?? null
    this.requestId = init.requestId ?? null
    this.details = init.details ?? null
    if (init.cause !== undefined) {
      ;(this as { cause?: unknown }).cause = init.cause
    }
  }

  /** 已经是 ApiError 时原样返回，避免多层包装丢失 requestId。 */
  static from(error: unknown): ApiError {
    if (error instanceof ApiError) {
      return error
    }
    return new ApiError({
      kind: 'unexpected',
      message: error instanceof Error ? error.message : '未知错误',
      cause: error
    })
  }

  /**
   * 供界面展示的一句话描述（不含堆栈）。
   *
   * 不拼接 requestId：那串十六进制对用户是噪声，且会把正文挤成两行。
   * 排查时仍可在页面外壳页脚看到最近一次请求 ID（见 App.vue），
   * 字段本身也保留在 {@link ApiError.requestId} 上。
   */
  toDisplayText(): string {
    return this.message
  }
}
