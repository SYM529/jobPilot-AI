import { spawn, type ChildProcess } from 'node:child_process'
import { existsSync } from 'node:fs'
import path from 'node:path'
import { fileURLToPath } from 'node:url'
import { expect, test } from '@playwright/test'
import {
  apiAccessToken,
  collectPageErrors,
  loginWithUi,
  openFirstApplication,
  waitForService
} from './support'

/**
 * BYOK 端到端 E2E（真实后端 + 真实 AI 服务 + mock 模型服务商）。
 *
 * 链路：设置页保存个人 Key → 测试连接 → 申请材料详情「重新核验」→
 * AI 服务用该 Key 调 mock provider → 面板展示 `LLM 语义审查 / CLEAN`。
 *
 * mock LLM 由本套件自行启动（0.0.0.0，AI 容器经 host.docker.internal 访问）；
 * 前置：BYOK 已启用且 allowHttp=true（本地开发开关）、AI 容器可解析 host.docker.internal。
 * 套件自包含：自行保存 mock 凭据，结束后删除回到未配置基线，不依赖账号预置状态。
 */

const E2E_DIR = path.dirname(fileURLToPath(import.meta.url))
const MOCK_PORT = Number(process.env.E2E_MOCK_PORT ?? 18081)
const MOCK_BASE_URL = `http://host.docker.internal:${MOCK_PORT}/v1`
const API_BASE = process.env.E2E_API_TARGET ?? 'http://127.0.0.1:8081'
const TEST_KEY = 'sk-e2e-byok-key-1234'

let mockProc: ChildProcess | null = null

async function api(pathname: string, method: string, body?: unknown): Promise<{
  status: number
  json: { code?: number; data?: unknown }
}> {
  const token = await apiAccessToken()
  const response = await fetch(`${API_BASE}/api/v1${pathname}`, {
    method,
    headers: {
      'Content-Type': 'application/json',
      Authorization: `Bearer ${token}`
    },
    body: body === undefined ? undefined : JSON.stringify(body)
  })
  return { status: response.status, json: (await response.json()) as { code?: number; data?: unknown } }
}

async function saveCredential(credential: {
  provider: string
  baseUrl: string
  model: string
  apiKey: string
}): Promise<void> {
  const result = await api('/me/ai-credential', 'PUT', credential)
  expect(result.status).toBe(200)
  expect(result.json.code).toBe(0)
}

test.beforeAll(async () => {
  const pyWin = path.resolve(E2E_DIR, '..', '..', 'ai', '.venv', 'Scripts', 'python.exe')
  const pyPosix = path.resolve(E2E_DIR, '..', '..', 'ai', '.venv', 'bin', 'python')
  const python = process.env.E2E_PYTHON ?? (existsSync(pyWin) ? pyWin : pyPosix)
  mockProc = spawn(python, [path.join(E2E_DIR, 'mock-llm.py'), String(MOCK_PORT)], {
    stdio: 'ignore'
  })
  await waitForService(`http://127.0.0.1:${MOCK_PORT}/v1/models`)
})

test.afterAll(async () => {
  if (mockProc) {
    mockProc.kill()
    mockProc = null
  }
  // 测试账号是专用 E2E 账号：删除套件写入的 mock 凭据，回到未配置基线，
  // 不留指向已停 mock 的不可达地址，也不依赖任何账号预置状态（幂等）。
  await api('/me/ai-credential', 'DELETE')
})

test.describe('BYOK 端到端（设置 Key → 测试连接 → 语义核验走 LLM）', () => {
  test('设置页保存个人 Key 并测试连接成功，密钥不回显', async ({ page }) => {
    const errors = collectPageErrors(page)
    await loginWithUi(page, '/settings')

    await page.getByPlaceholder('https://api.deepseek.com/v1').fill(MOCK_BASE_URL)
    await page.getByPlaceholder('deepseek-chat').fill('mock-model')
    await page.getByPlaceholder('sk-...').fill(TEST_KEY)

    // 测试连接：mock provider 返回 "ok" → 前端显示成功文案（含模型名）
    await page.getByRole('button', { name: '测试连接' }).click()
    await expect(page.getByText(/连接正常（\d+ms，模型 mock-model）/)).toBeVisible({ timeout: 20_000 })

    // 保存：状态区显示已配置，密钥只显示尾号，不回显明文
    await page.getByRole('button', { name: '保存', exact: true }).click()
    await expect(page.getByText('已保存；密钥仅加密存储，不会回显')).toBeVisible()
    await expect(page.getByText('已配置', { exact: true }).first()).toBeVisible()
    await expect(page.getByText('…1234')).toBeVisible()
    await expect(page.getByText(TEST_KEY, { exact: true })).toHaveCount(0)

    expect(errors).toEqual([])
  })

  test('材料核验走用户 Key：语义审查模式为 LLM 且结论为 CLEAN', async ({ page }) => {
    const errors = collectPageErrors(page)

    // 确保凭据指向 mock（端到端不依赖上一用例的执行顺序）
    await saveCredential({
      provider: 'openai_compatible',
      baseUrl: MOCK_BASE_URL,
      model: 'mock-model',
      apiKey: TEST_KEY
    })

    await loginWithUi(page, '/applications')
    await openFirstApplication(page)

    // 审批核对区的核验面板：重新核验 → 调用真实后端 → AI 用用户 Key 调 mock
    const panel = page.locator('.vp').first()
    await expect(panel).toBeVisible()
    await panel.getByRole('button', { name: '重新核验' }).click()

    // 断言端到端结果：LLM 模式（证明走的是用户 Key，而非 STRUCTURAL_ONLY 降级）
    await expect(panel.getByText('LLM 语义审查')).toBeVisible({ timeout: 20_000 })
    await expect(panel.getByText('未发现问题', { exact: true })).toBeVisible()
    await expect(panel.getByText('mock semantic review: CLEAN')).toBeVisible()

    expect(errors).toEqual([])
  })
})
