import { defineStore } from 'pinia'

import {
  fetchCurrentUser,
  getAccessToken,
  login as apiLogin,
  logout as apiLogout,
  logoutAllDevices,
  refreshSession
} from '../api/auth'
import type { MePayload } from '../api/auth'

/**
 * 认证状态（E.2-C2-c）。
 *
 * <p>边界约定（提示词 §四.5）：
 * - access token 只存在于 `api/auth.ts` 的受控内存态，本 store 不持有令牌本身，
 *   只持有派生状态（authenticated / user / authUnavailable）；
 * - <b>不持久化</b>：刷新页面后内存态丢失，由 {@link restoreSession} 用
 *   refresh cookie 轮换一次恢复——不从任何 storage 读取；
 * - `authUnavailable = true` 表示后端认证能力 503：这是"服务不可用"，
 *   不得伪装成"密码错误"，也不得因此清空用户状态或强制登出；
 * - 本阶段不提供登录页 UI（属 C3），store 只做能力底座，不伪造任何登录成功。
 */
export const useAuthStore = defineStore('auth', {
  state: () => ({
    /** 当前用户身份（/users/me 的真实返回，不伪造）。 */
    user: null as MePayload | null,
    /** 是否已登录（派生自内存 access token，非持久化）。 */
    authenticated: false,
    /** 认证后端不可用（503 语义）；恢复后由 tryRestoreSession 复位。 */
    authUnavailable: false,
    /** 最近一次会话恢复尝试是否已完成（避免重复触发轮换）。 */
    restoreAttempted: false
  }),

  actions: {
    /** 登录（A-2）：成功后拉取真实身份。失败异常原样抛出（登录页负责展示）。 */
    async signIn(email: string, password: string): Promise<void> {
      await apiLogin(email, password)
      this.authenticated = true
      this.authUnavailable = false
      await this.loadCurrentUser()
    },

    /** 用内存 access token（或 refresh cookie 轮换）拉取真实身份（A-6）。 */
    async loadCurrentUser(): Promise<void> {
      this.user = await fetchCurrentUser()
      this.authenticated = true
    },

    /**
     * 启动期会话恢复：内存无 token 时尝试用 refresh cookie 轮换一次（A-3）。
     * 失败（40103/40104）→ 未登录，静默返回 false；503 → 标记服务不可用。
     */
    async restoreSession(): Promise<boolean> {
      this.restoreAttempted = true
      if (getAccessToken() !== null) {
        try {
          await this.loadCurrentUser()
          return true
        } catch {
          this.authenticated = false
        }
      }
      const refreshed = await refreshSession()
      if (!refreshed) {
        this.authenticated = false
        this.user = null
        return false
      }
      this.authenticated = true
      this.authUnavailable = false
      await this.loadCurrentUser()
      return true
    },

    /** 登出当前设备（A-4，幂等）。 */
    async signOut(): Promise<void> {
      await apiLogout()
      this.authenticated = false
      this.user = null
    },

    /** 登出全部设备（A-5）。 */
    async signOutAllDevices(): Promise<void> {
      await logoutAllDevices()
      this.authenticated = false
      this.user = null
    },

    /** 认证后端不可用标记（503 语义，由调用方在捕获 503 时设置）。 */
    markAuthUnavailable(): void {
      this.authUnavailable = true
    },

    /** 会话失效（40103/40104）：清空派生状态。 */
    clearSession(): void {
      this.authenticated = false
      this.user = null
    }
  }
})
