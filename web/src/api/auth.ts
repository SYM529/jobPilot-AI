/**
 * 认证 API 客户端（E.2-C2-c，契约 A-2/A-3/A-4/A-5/A-6）。
 *
 * <p>安全边界（提示词 §四.5）：
 * - access token 只保存在<b>本模块的内存变量</b>，不写 localStorage / sessionStorage；
 * - refresh token 由后端 HttpOnly cookie 管理，前端<b>读不到也不需要读</b>；
 * - 409（并发刷新冲突）按契约串行重试一次，<b>不清空用户状态、不强制登出</b>；
 * - 40103/40104（会话失效/重放）才清空内存态；
 * - 本模块不伪造任何登录成功状态——一切以真实响应为准。
 */

import { API_BASE_URL, createRequestId, request, configureAuthIntegration } from './http'
import { ApiError } from './errors'
import { createRefreshCoordinator } from './sessionRefresh'
import type { LockManagerLike } from './sessionRefresh'
import { clearRotationKey, readRotationKey, saveRotationKey } from './rotationKey'

/** 后端令牌响应（契约 A-2/A-3 成功体；R3f 起登录可能带加性 rotationKey）。 */
export interface TokenPayload {
  accessToken: string
  tokenType: string
  expiresIn: number
  /** 仅登录响应可能携带；轮换响应没有该字段。 */
  rotationKey?: string
}

/** 当前用户身份（契约 A-6 成功体；刻意不含 id）。 */
export interface MePayload {
  email: string
  displayName: string
  status: string
  createdAt: string
}

/**
 * 受控内存态：仅此模块持有 access token。
 * 不持久化——刷新页面即丢失，由「启动时用 refresh cookie 轮换一次」恢复（见 auth store）。
 */
let accessToken: string | null = null

export function getAccessToken(): string | null {
  return accessToken
}

export function setAccessToken(value: string | null): void {
  accessToken = value
}

export function clearAccessToken(): void {
  accessToken = null
}

/** 轮换端点的 CSRF 双保险头（契约 §0.1）。 */
const CSRF_HEADERS = { 'X-Requested-With': 'XMLHttpRequest' }

/**
 * 轮换一次（E.22-A 改造）。
 *
 * <p><b>为什么这里不走 axios 而用 fetch</b>：只有 fetch 支持 {@code keepalive}。
 * 轮换最危险的时刻正是文档即将卸载（刷新页面、点击链接跳转）：没有 keepalive 时
 * 请求被取消，服务端可能已经消费掉旧 token，而响应里的 {@code Set-Cookie} 永远不会
 * 落到浏览器 —— 下一个文档只能拿旧 cookie 去轮换，必然 40901，重试后仍失败，
 * 用户被踢回登录页（Q-4 的真实成因）。{@code keepalive:true} 让请求与响应在文档
 * 卸载后继续完成，新 cookie 正常落地（浏览器实测：有 keepalive → cookie 生效；
 * 无 keepalive → cookie 丢失）。
 *
 * <p>请求语义与原先完全一致：同一 URL、同一 CSRF 头、同样的响应信封校验；
 * 错误仍收敛为 {@link ApiError}（40901 的判定依赖它）。
 */
async function rotateOnce(): Promise<TokenPayload> {
  const rotationKey = readRotationKey()
  const headers: Record<string, string> = {
    ...CSRF_HEADERS,
    'X-Request-Id': createRequestId()
  }
  if (rotationKey) {
    headers['X-Rotation-Id'] = rotationKey
  }
  let response: Response
  try {
    response = await fetch(`${API_BASE_URL}/auth/sessions/rotations`, {
      method: 'POST',
      keepalive: true,
      credentials: 'same-origin',
      cache: 'no-store',
      headers
    })
  } catch (cause) {
    throw new ApiError({ kind: 'network', message: '无法连接后端服务', cause })
  }

  const text = await response.text()
  let body: { code?: number; message?: string; requestId?: string; data?: TokenPayload } | null = null
  try {
    body = text.length > 0 ? JSON.parse(text) : null
  } catch {
    body = null
  }

  if (!response.ok || !body || typeof body.code !== 'number' || body.code !== 0) {
    throw new ApiError({
      kind: 'business',
      code: typeof body?.code === 'number' ? body.code : null,
      message: body?.message ?? `请求失败（HTTP ${response.status}）`,
      httpStatus: response.status,
      requestId: body?.requestId ?? null
    })
  }

  const payload = body.data
  if (!payload || typeof payload.accessToken !== 'string' || payload.accessToken.length === 0) {
    throw new ApiError({
      kind: 'unexpected',
      message: '后端响应结构不符合约定',
      httpStatus: response.status
    })
  }
  return payload
}

/**
 * 会话恢复协调器（E.22-A）：单文档单飞 + 跨文档互斥（`navigator.locks`）。
 * 具体语义见 {@link createRefreshCoordinator} 的注释。
 */
const refreshCoordinator = createRefreshCoordinator({
  rotate: rotateOnce,
  isConcurrentConflict: (error) => error instanceof ApiError && error.code === 40901,
  locks:
    typeof navigator !== 'undefined' && 'locks' in navigator
      ? (navigator.locks as unknown as LockManagerLike)
      : null,
  onToken: (token) => {
    accessToken = token
  },
  onFailure: (error) => {
    // 只有"会话已失效/重放"才清 rotationKey；503/网络错误保留，服务恢复后可继续
    if (error instanceof ApiError && (error.code === 40103 || error.code === 40104 || error.code === 42202)) {
      clearRotationKey()
    }
  }
})

/**
 * 轮换会话。
 *
 * <p>409（40901，并发冲突）在<b>锁内</b>串行重试一次——同一 cookie、不清状态；
 * 其它失败（40103/40104/42202/503…）一律视为刷新失败，交由调用方决定
 * （40104/40103 清状态；503 标记服务不可用，不清状态也不伪装密码错误）。
 *
 * <p>并发调用（同文档的多个 401、守卫与拦截器同时触发）共享同一次轮换；
 * 跨标签页/跨文档由 Web Locks 串行化，后来者拿到的是前者已换好的 cookie。
 */
export async function refreshSession(): Promise<boolean> {
  return refreshCoordinator.refresh()
}

/** 注册响应（契约 A-1：不含 id、不含令牌；status 为后端写入的初始状态）。 */
export interface RegisterPayload {
  email: string
  displayName: string
  status: string
  createdAt: string
}

/**
 * 注册（契约 A-1）：201 返回用户基本信息；<b>不自动登录</b>——不设置任何令牌、
 * 不创建会话，调用方随后走 login（契约明文"注册与发令牌是两个职责"）。
 * 邮箱由后端统一规范化（Q-04），前端只做形态提示性校验。
 */
export async function register(
  email: string,
  password: string,
  displayName: string
): Promise<RegisterPayload> {
  return request<RegisterPayload>({
    method: 'post',
    url: '/users',
    data: { email, password, displayName }
  })
}

/** 登录（契约 A-2）：成功返回令牌并保存到内存。 */
export async function login(email: string, password: string): Promise<TokenPayload> {
  const payload = await request<TokenPayload>({
    method: 'post',
    url: '/auth/sessions',
    data: { email, password }
  })
  accessToken = payload.accessToken
  // R3f：保存服务端签发的 rotationKey；未启用时清除旧值（账号切换/服务端未配置）
  saveRotationKey(payload.rotationKey, email)
  return payload
}

/** 登出当前设备（契约 A-4，幂等）：无论结果如何都清空内存态。 */
export async function logout(): Promise<void> {
  try {
    await request<null>({ method: 'delete', url: '/auth/sessions/current' })
  } finally {
    accessToken = null
    clearRotationKey()
  }
}

/** 登出全部设备（契约 A-5，需要 access token）。 */
export async function logoutAllDevices(): Promise<void> {
  try {
    await request<null>({ method: 'delete', url: '/auth/sessions' })
  } finally {
    accessToken = null
    clearRotationKey()
  }
}

/** 当前用户身份（契约 A-6）。 */
export async function fetchCurrentUser(): Promise<MePayload> {
  return request<MePayload>({ method: 'get', url: '/users/me' })
}

/**
 * 把认证能力接入统一 HTTP 客户端：
 * - 每个请求自动带 `Authorization: Bearer <accessToken>`（由 http.ts 调用 getAccessToken）；
 * - 401 且非认证端点自身 → 用 refresh cookie 轮换一次，成功则重放原请求；
 * - 轮换失败（会话已失效）→ 清空内存态（用户回到未登录）。
 */
configureAuthIntegration({
  getAccessToken: () => accessToken,
  refreshSession,
  onSessionExpired: () => {
    accessToken = null
    clearRotationKey()
  }
})
