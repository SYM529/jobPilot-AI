/**
 * 个人资料 API 客户端（E.2-D2，契约 E-1/E-2，依据 E.2-D1 正式裁决 U-1~U-7）。
 *
 * <p>边界：
 * - 资料端点是<b>独立的档案资源</b>（/users/me/profile），与账号资源（/users/me）不合并；
 * - 本模块不持有任何凭据（令牌由 auth.ts 的受控内存态 + http.ts 统一注入）；
 * - 空值语义（U-7）：null / 缺省 / 空字符串 = 清空字段；空数组归一为 null；
 *   响应中的空列表呈现为 null——本模块原样透传，不做二次包装；
 * - 不伪造保存成功：一切以真实响应为准，失败时由调用方保留用户输入。
 */

import { request } from './http'

/** 档案数据（契约 E-1/E-2 成功体；刻意不含 id/userId/createdAt）。 */
export interface ProfilePayload {
  headline: string | null
  summary: string | null
  location: string | null
  targetRoles: string[] | null
  workplacePrefs: string[] | null
}

/** PUT 请求体（PUT 整体替换：全部 5 个内容字段，未提交 = 清空）。 */
export interface ProfileUpdatePayload {
  headline: string | null
  summary: string | null
  location: string | null
  targetRoles: string[] | null
  workplacePrefs: string[] | null
}

/** 读取当前用户档案（契约 E-1）。404 40402 = 尚无档案（可走 PUT 首次建档）。 */
export async function fetchProfile(): Promise<ProfilePayload> {
  return request<ProfilePayload>({ method: 'get', url: '/users/me/profile' })
}

/**
 * 整体替换 + upsert（契约 E-2）：档案不存在时由后端创建（U-2）。
 * 成功返回<b>数据库回读</b>的持久化状态。
 */
export async function saveProfile(payload: ProfileUpdatePayload): Promise<ProfilePayload> {
  return request<ProfilePayload>({ method: 'put', url: '/users/me/profile', data: payload })
}
