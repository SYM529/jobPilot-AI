import axios from 'axios'
import type { AxiosError, AxiosInstance, AxiosRequestConfig, InternalAxiosRequestConfig } from 'axios'

import { ApiError } from './errors'
import type { ApiResponse, FieldViolation } from './types'

/** API 基础路径：默认对齐后端 `/api/v1`，可用 `VITE_API_BASE_URL` 覆盖（不硬编码域名）。 */
export const API_BASE_URL = import.meta.env.VITE_API_BASE_URL ?? '/api/v1'

/** 统一超时（毫秒）。显式声明，避免各调用点各自为政。 */
export const DEFAULT_TIMEOUT_MS = 15_000

/**
 * AI 参与的长请求超时（毫秒）：后端 AI 读取超时为 30s（AiServiceProperties），
 * 这里保留余量，供匹配 / 材料生成 / 语义核验等同步 AI 调用使用。
 */
export const AI_REQUEST_TIMEOUT_MS = 60_000

/**
 * 统一 Axios 实例（E.2-A2）。
 *
 * 约定：
 * - 只处理 JSON；
 * - 每个请求带 `X-Request-Id`，便于与服务端日志对账；
 * - HTTP 错误与业务错误码统一转换为 {@link ApiError}，调用方无需判断 Axios 细节。
 *
 * 安全：本文件不含任何密钥；认证头由后续阶段在授权范围内加入。
 */
export const http: AxiosInstance = axios.create({
  baseURL: API_BASE_URL,
  timeout: DEFAULT_TIMEOUT_MS,
  headers: {
    'Content-Type': 'application/json'
  }
})

/** 生成请求 ID：优先用浏览器原生 UUID，缺失时退化为时间戳+随机串。 */
export function createRequestId(): string {
  const cryptoApi = globalThis.crypto
  if (cryptoApi && typeof cryptoApi.randomUUID === 'function') {
    return cryptoApi.randomUUID()
  }
  return `web-${Date.now().toString(36)}-${Math.random().toString(36).slice(2, 10)}`
}

/** 从响应头里兜底取请求 ID（响应体不可用时使用）。 */
function pickRequestIdFromHeaders(headers: unknown): string | null {
  if (!headers || typeof headers !== 'object') {
    return null
  }
  const record = headers as Record<string, unknown>
  const value = record['x-request-id'] ?? record['X-Request-Id']
  return typeof value === 'string' && value.length > 0 ? value : null
}

/**
 * 从失败响应的 `data` 中提取字段级校验明细。
 *
 * 约定形状（`api-convention.md` §2.4 唯一例外）：`data = { errors: [{ field, reason }] }`。
 * **不是裸数组**——因此这里先取 `errors` 再校验元素，形状不符一律返回 null，
 * 宁可丢明细也不要把半个结构当明细渲染给用户。
 */
function extractDetails(data: unknown): FieldViolation[] | null {
  if (typeof data !== 'object' || data === null) {
    return null
  }
  const errors = (data as { errors?: unknown }).errors
  if (!Array.isArray(errors)) {
    return null
  }
  const violations = errors.filter((item): item is FieldViolation => {
    if (typeof item !== 'object' || item === null) {
      return false
    }
    const candidate = item as Partial<FieldViolation>
    return typeof candidate.field === 'string' && typeof candidate.reason === 'string'
  })
  return violations.length > 0 ? violations : null
}

/** 把任意异常收敛为 {@link ApiError}。 */
function toApiError(error: unknown): ApiError {
  if (error instanceof ApiError) {
    return error
  }
  if (axios.isAxiosError(error)) {
    const axiosError = error as AxiosError<ApiResponse<unknown>>
    const response = axiosError.response
    if (!response) {
      const timedOut = axiosError.code === 'ECONNABORTED' || axiosError.code === 'ETIMEDOUT'
      return new ApiError({
        kind: timedOut ? 'timeout' : 'network',
        message: timedOut ? '请求超时，请稍后重试' : '无法连接后端服务',
        cause: error
      })
    }
    const body = response.data
    const requestId =
      typeof body?.requestId === 'string'
        ? body.requestId
        : pickRequestIdFromHeaders(response.headers)
    if (body && typeof body.code === 'number') {
      return new ApiError({
        kind: 'business',
        code: body.code,
        message: body.message || '请求失败',
        httpStatus: response.status,
        requestId,
        details: extractDetails(body.data),
        cause: error
      })
    }
    return new ApiError({
      kind: 'http',
      message: `请求失败（HTTP ${response.status}）`,
      httpStatus: response.status,
      requestId,
      cause: error
    })
  }
  return ApiError.from(error)
}

http.interceptors.request.use((config: InternalAxiosRequestConfig) => {
  if (!config.headers.has('X-Request-Id')) {
    config.headers.set('X-Request-Id', createRequestId())
  }
  const token = authIntegration?.getAccessToken()
  if (token && !config.headers.has('Authorization')) {
    config.headers.set('Authorization', `Bearer ${token}`)
  }
  return config
})

/** 认证集成钩子（由 `api/auth.ts` 注册，避免 http ↔ store 循环依赖）。 */
export interface AuthIntegration {
  /** 当前内存中的 access token（无登录时为 null）。 */
  getAccessToken(): string | null
  /** 用 refresh cookie 轮换一次；409 并发冲突的重试在实现内部处理。 */
  refreshSession(): Promise<boolean>
  /** 会话已失效（40103/40104）且无法恢复时清空内存态。 */
  onSessionExpired(): void
}

let authIntegration: AuthIntegration | null = null

/** 注册认证集成；重复注册覆盖（测试或热更新场景）。 */
export function configureAuthIntegration(integration: AuthIntegration): void {
  authIntegration = integration
}

http.interceptors.response.use(
  (response) => response,
  async (error: unknown) => {
    const apiError = toApiError(error)
    const config =
      axios.isAxiosError(error) ? ((error as AxiosError).config as InternalAxiosRequestConfig | undefined) : undefined
    const isAuthEndpoint =
      config?.method === 'post' && !!config.url?.includes('/auth/sessions')
    if (
      authIntegration &&
      config &&
      !isAuthEndpoint &&
      apiError.httpStatus === 401 &&
      apiError.code === 40101
    ) {
      // 同一请求只自动刷新/重放一次：刷新成功但重放仍 401 时不能无限轮换
      const retryConfig = config as InternalAxiosRequestConfig & { _authRetried?: boolean }
      if (retryConfig._authRetried) {
        authIntegration.onSessionExpired()
        return Promise.reject(apiError)
      }
      // access 过期：用 refresh cookie 轮换一次，成功则重放原请求
      const refreshed = await authIntegration.refreshSession()
      if (refreshed) {
        retryConfig._authRetried = true
        // 原请求携带的是已过期的 Authorization；删除后由请求拦截器写入刷新后的新 token
        retryConfig.headers.delete('Authorization')
        return http.request(retryConfig)
      }
      authIntegration.onSessionExpired()
    }
    return Promise.reject(apiError)
  }
)

/**
 * 发起请求并返回**完整响应信封**（含 requestId）。
 *
 * 适用于需要把 requestId 展示给用户的场景（排障）。
 *
 * @throws ApiError 网络失败、HTTP 非 2xx、业务码非 0、或响应结构不符
 */
export async function requestEnvelope<T>(config: AxiosRequestConfig): Promise<ApiResponse<T>> {
  try {
    const response = await http.request<ApiResponse<T>>(config)
    const body = response.data
    if (!body || typeof body.code !== 'number') {
      throw new ApiError({
        kind: 'unexpected',
        message: '后端响应结构不符合约定',
        httpStatus: response.status,
        requestId: pickRequestIdFromHeaders(response.headers)
      })
    }
    if (body.code !== 0) {
      throw new ApiError({
        kind: 'business',
        code: body.code,
        message: body.message || '请求失败',
        httpStatus: response.status,
        requestId: body.requestId,
        details: extractDetails(body.data)
      })
    }
    return body
  } catch (error) {
    throw toApiError(error)
  }
}

/**
 * 发起请求并只返回 `data` 字段。
 *
 * @throws ApiError 同 {@link requestEnvelope}
 */
export async function request<T>(config: AxiosRequestConfig): Promise<T> {
  const envelope = await requestEnvelope<T>(config)
  return envelope.data as T
}
