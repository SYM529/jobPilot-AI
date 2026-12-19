import { requireCredentials } from './env'

/**
 * E2E 全局前置检查：账号就绪 + 后端就绪。
 * 失败时给出可操作的提示，而不是让用例在页面里莫名超时。
 */
export default async function globalSetup(): Promise<void> {
  requireCredentials()

  const apiBase = process.env.E2E_API_TARGET ?? 'http://127.0.0.1:8081'
  let status = 0
  let body = ''
  try {
    const response = await fetch(`${apiBase}/api/v1/ready`)
    status = response.status
    body = await response.text()
  } catch (error) {
    throw new Error(
      `E2E 前置检查失败：后端 ${apiBase} 不可达。请先启动后端（docker compose up -d 并等待 healthy）。原因：${String(error)}`
    )
  }
  if (status !== 200) {
    throw new Error(
      `E2E 前置检查失败：GET ${apiBase}/api/v1/ready 返回 HTTP ${status}：${body.slice(0, 200)}`
    )
  }
  console.log(`[e2e] 后端就绪：${apiBase}/api/v1/ready`)
}
