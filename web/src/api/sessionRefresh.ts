/**
 * 会话恢复协调器（E.22-A，修 Q-4）。
 *
 * <h2>为什么需要它</h2>
 * 旧实现里 `refreshSession()` 每被调用一次就发一个 `POST /auth/sessions/rotations`，
 * 于是三种并发都能撞在一起：
 * <ol>
 *   <li><b>同文档内</b>：路由守卫的 `restoreSession()` 与 401 拦截器对每个并发 401 的
 *       `refreshSession()` 同时触发（N 个请求 → N 次轮换）；</li>
 *   <li><b>跨文档</b>：一次 protected 导航触发一次恢复，刷新页面/新开标签页各算一次；</li>
 *   <li><b>服务端</b>：refresh token 一次性消费（`SELECT … FOR UPDATE` + 条件 UPDATE），
 *       只有第一个能赢，其余命中 `revoke_reason='rotated'`；10 秒窗口内服务端按
 *       `CONCURRENT_REFRESH → 40901` 返回（**不撤销 family**，这是正确的安全语义）。</li>
 * </ol>
 * 前端随后「用同一个旧 cookie 立刻重试一次」，在快速 reload 场景下新 cookie 可能还没落到
 * 浏览器（轮换响应随文档卸载被丢弃），第二次必然再次 40901 → 用户被踢回登录页。
 *
 * <h2>本模块负责的协调</h2>
 * <ul>
 *   <li><b>单文档单飞</b>：并发调用共享同一个在途 Promise，只发一次轮换；</li>
 *   <li><b>跨文档/跨标签页互斥</b>：注入 {@link LockManagerLike}（浏览器 `navigator.locks`，
 *       同源、独占、文档销毁自动释放）后，同一时刻只有一处在轮换；后来者在拿到锁之后再发请求，
 *       此时浏览器 cookie jar 里已是前者换来的新 cookie，因此不需要第二个失败请求；</li>
 *   <li><b>失败语义不变</b>：40901 只串行重试<b>一次</b>（契约 §3），其余错误立即失败；
 *       绝不无限重试、绝不伪造成功。</li>
 * </ul>
 *
 * <p>本模块<b>不</b>关心 HTTP 细节与令牌存放——轮换请求、错误判定、令牌落位全部由调用方注入，
 * 因此可以在 Node 里用假 lock / 假 rotate 直接验证并发行为。
 */

/** 一次成功轮换的产物（调用方负责把令牌放进内存态）。 */
export interface RotateSuccess {
  accessToken: string
}

/** 真正的轮换动作（由 api/auth.ts 注入，内部使用 keepalive 请求）。 */
export type RotateFn = () => Promise<RotateSuccess>

/** `navigator.locks` 的最小形状（只用到独占模式）。 */
export interface LockManagerLike {
  request<T>(name: string, options: { mode: 'exclusive' }, callback: () => Promise<T>): Promise<T>
}

/** 协调器依赖（全部可注入，便于测试）。 */
export interface RefreshCoordinatorDeps {
  /** 执行一次轮换；失败时抛错。 */
  rotate: RotateFn
  /** 判断某个错误是否为「并发刷新冲突」（40901）。 */
  isConcurrentConflict: (error: unknown) => boolean
  /** 跨文档互斥锁；不可用时传 null（退化为单文档单飞）。 */
  locks?: LockManagerLike | null
  /** 锁名（同源共享，默认 `jobpilot:auth:rotate`）。 */
  lockName?: string
  /** 轮换成功后的回调（写入内存 access token）。 */
  onToken?: (accessToken: string) => void
  /**
   * 轮换最终失败的回调（R3f）：调用方据此在 40103/40104/42202 时清除 rotationKey。
   * 503/网络错误不应清理（服务端恢复后仍可继续）。
   */
  onFailure?: (error: unknown) => void
}

export interface RefreshCoordinator {
  /** 恢复会话：成功 true；失败（含 40901 重试后仍失败）false。 */
  refresh(): Promise<boolean>
  /** 是否有在途恢复（测试与诊断用）。 */
  isRefreshing(): boolean
}

/** 默认锁名：同源所有标签页共用同一把锁。 */
export const DEFAULT_LOCK_NAME = 'jobpilot:auth:rotate'

/**
 * 创建协调器。
 *
 * @param deps 注入依赖（见 {@link RefreshCoordinatorDeps}）
 */
export function createRefreshCoordinator(deps: RefreshCoordinatorDeps): RefreshCoordinator {
  const lockName = deps.lockName ?? DEFAULT_LOCK_NAME
  let inFlight: Promise<boolean> | null = null

  /** 一次轮换 + 至多一次 40901 串行重试（契约 §3）。 */
  async function rotateWithSingleRetry(): Promise<boolean> {
    try {
      const result = await deps.rotate()
      deps.onToken?.(result.accessToken)
      return true
    } catch (error) {
      if (!deps.isConcurrentConflict(error)) {
        deps.onFailure?.(error)
        return false
      }
      // 40901：另一处刚刚换到了新 cookie，串行重试一次即止
      try {
        const result = await deps.rotate()
        deps.onToken?.(result.accessToken)
        return true
      } catch (retryError) {
        deps.onFailure?.(retryError)
        return false
      }
    }
  }

  /** 在跨文档锁内执行（无锁能力时直接执行，单文档单飞仍然生效）。 */
  function runExclusive(): Promise<boolean> {
    if (!deps.locks) {
      return rotateWithSingleRetry()
    }
    try {
      return deps.locks.request(lockName, { mode: 'exclusive' }, rotateWithSingleRetry)
    } catch {
      // 锁 API 异常（非安全上下文/被禁用）：退化为直接执行，不阻断恢复
      return rotateWithSingleRetry()
    }
  }

  function refresh(): Promise<boolean> {
    if (inFlight !== null) {
      return inFlight
    }
    const run = (async (): Promise<boolean> => {
      try {
        return await runExclusive()
      } catch {
        return false
      }
    })()
    inFlight = run
    void run.finally(() => {
      if (inFlight === run) {
        inFlight = null
      }
    })
    return run
  }

  return {
    refresh,
    isRefreshing: () => inFlight !== null
  }
}
