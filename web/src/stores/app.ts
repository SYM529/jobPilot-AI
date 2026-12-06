import { defineStore } from 'pinia'

import type { ApiError } from '../api/errors'

/** 最近一次失败的摘要（仅用于界面提示与排障，不缓存敏感内容）。 */
export interface LastErrorSummary {
  code: number | null
  message: string
  requestId: string | null
}

/**
 * 应用级状态（E.2-A2）。
 *
 * 本阶段只包含布局状态与错误追踪；
 * **不含**用户身份、Token、租户信息 —— 认证与多租户属后续阶段。
 */
export const useAppStore = defineStore('app', {
  state: () => ({
    /** 应用是否已完成一次启动期初始化（本阶段仅作占位，不涉及网络）。 */
    bootstrapped: false,
    /** 侧边导航是否收起（窄屏时由布局自动控制）。 */
    sidebarCollapsed: false,
    /** 最近一次成功请求的请求 ID，便于用户报障时提供。 */
    lastRequestId: null as string | null,
    /** 最近一次失败的摘要；成功后清空。 */
    lastError: null as LastErrorSummary | null
  }),

  getters: {
    hasError: (state): boolean => state.lastError !== null
  },

  actions: {
    markBootstrapped(): void {
      this.bootstrapped = true
    },

    toggleSidebar(): void {
      this.sidebarCollapsed = !this.sidebarCollapsed
    },

    setSidebarCollapsed(collapsed: boolean): void {
      this.sidebarCollapsed = collapsed
    },

    /** 记录一次成功请求的请求 ID。 */
    recordRequestId(requestId: string | null): void {
      this.lastRequestId = requestId
    },

    /**
     * 记录一次失败。
     *
     * 入参使用结构化只读形状而非 `ApiError` 实例，
     * 避免 store 反向依赖 api 模块造成循环引用。
     */
    recordError(error: Pick<ApiError, 'code' | 'message' | 'requestId'>): void {
      this.lastError = {
        code: error.code,
        message: error.message,
        requestId: error.requestId
      }
      if (error.requestId) {
        this.lastRequestId = error.requestId
      }
    },

    clearError(): void {
      this.lastError = null
    }
  }
})
