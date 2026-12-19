/**
 * 个人模型密钥（BYOK）API 客户端（E.24-A）。
 *
 * 边界：
 * - 任何响应都不回显明文密钥，只有 `keyHint`（末四位）；
 * - `test` 失败是"业务结论"（HTTP 200 + ok=false），不是异常；
 * - 未配置返回 `configured=false`（HTTP 200），前端据此显示"去配置"引导。
 */

import { request } from './http'

/** 掩码视图（无任何密钥材料）。 */
export interface AiCredentialView {
  configured: boolean
  provider: string | null
  baseUrl: string | null
  model: string | null
  keyHint: string | null
  status: string | null
  lastVerifiedAt: string | null
  updatedAt: string | null
}

/** 连接测试结果（类别化结论）。 */
export interface AiCredentialTestResult {
  ok: boolean
  latencyMs: number
  model: string
  message: string
}

/** 保存/测试入参；apiKey 省略表示沿用已存密钥。 */
export interface AiCredentialRequest {
  provider: string
  baseUrl: string
  model: string
  apiKey?: string
}

export async function getAiCredential(): Promise<AiCredentialView> {
  return request<AiCredentialView>({ method: 'get', url: '/me/ai-credential' })
}

export async function saveAiCredential(payload: AiCredentialRequest): Promise<AiCredentialView> {
  return request<AiCredentialView>({ method: 'put', url: '/me/ai-credential', data: payload })
}

export async function deleteAiCredential(): Promise<AiCredentialView> {
  return request<AiCredentialView>({ method: 'delete', url: '/me/ai-credential' })
}

export async function testAiCredential(
  payload: AiCredentialRequest
): Promise<AiCredentialTestResult> {
  return request<AiCredentialTestResult>({
    method: 'post',
    url: '/me/ai-credential/test',
    data: payload,
    timeout: 30_000
  })
}

/** 常用 OpenAI 兼容服务商预设（baseUrl；不含任何密钥）。 */
export const PROVIDER_PRESETS: ReadonlyArray<{ label: string; baseUrl: string }> = [
  { label: 'DeepSeek', baseUrl: 'https://api.deepseek.com/v1' },
  { label: '智谱 AI', baseUrl: 'https://open.bigmodel.cn/api/paas/v4' },
  { label: '阿里百炼', baseUrl: 'https://dashscope.aliyuncs.com/compatible-mode/v1' },
  { label: '月之暗面', baseUrl: 'https://api.moonshot.cn/v1' },
  { label: '自定义', baseUrl: '' }
]
