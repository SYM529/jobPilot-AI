import { execFileSync } from 'node:child_process'
import { existsSync, readFileSync } from 'node:fs'
import path from 'node:path'
import { fileURLToPath } from 'node:url'
import { expect, type Page } from '@playwright/test'
import { requireCredentials } from './env'

const E2E_DIR = path.dirname(fileURLToPath(import.meta.url))
const AI_VENV_PYTHON = path.resolve(E2E_DIR, '..', '..', 'ai', '.venv', 'Scripts', 'python.exe')
const AI_VENV_PYTHON_POSIX = path.resolve(E2E_DIR, '..', '..', 'ai', '.venv', 'bin', 'python')

/**
 * 收集页面未捕获异常（pageerror），用例结束时断言为空——
 * 组件解析失败、运行时崩溃这类静态断言查不出的问题会在这里暴露。
 */
export function collectPageErrors(page: Page): string[] {
  const errors: string[] = []
  page.on('pageerror', (error) => errors.push(error.message))
  return errors
}

/** 通过登录页真实登录（覆盖登录 UI 与鉴权流程），并等待跳转到 redirect 页。 */
export async function loginWithUi(page: Page, redirect = '/applications'): Promise<void> {
  const { email, password } = requireCredentials()
  await page.goto(`/login?redirect=${encodeURIComponent(redirect)}`)
  await expect(page.getByText('登录 JobPilot AI')).toBeVisible()
  await page.getByPlaceholder('user@example.com').fill(email)
  await page.getByPlaceholder('登录密码').fill(password)
  await page.locator('form button[type="submit"]').click()
  await expect(page).not.toHaveURL(/\/login/)
  await expect(page).toHaveURL(new RegExp(`${escapeRegExp(redirect)}$`))
}

/** 从投递记录页点「详情」进入第一条申请，返回申请 ID（不硬编码 ID，跟随数据）。 */
export async function openFirstApplication(page: Page): Promise<string> {
  await page.goto('/applications')
  const detail = page.getByRole('button', { name: '详情', exact: true })
  await expect(detail.first()).toBeVisible()
  await detail.first().click()
  await expect(page).toHaveURL(/\/applications\/\d+$/)
  const match = /\/applications\/(\d+)$/.exec(page.url())
  if (!match) {
    throw new Error(`无法从 URL 解析申请 ID：${page.url()}`)
  }
  // 详情加载完成：当前材料版本的导出按钮出现
  await expect(page.getByRole('button', { name: '导出 DOCX' })).toBeVisible()
  return match[1]
}

function escapeRegExp(value: string): string {
  return value.replace(/[.*+?^${}()|[\]\\]/g, '\\$&')
}

/**
 * 读取当前版本抽屉里的完整正文（服务端落库原文），作为导出文件内容断言的预期值。
 * 从「材料正文（完整）」下的 <pre> 取文本，避免从编辑框取（编辑框可能被用户改动）。
 */
export async function readCurrentVersionContent(page: Page): Promise<string> {
  const drawer = page.locator('.el-drawer').filter({ hasText: '材料正文（完整）' })
  await expect(drawer).toBeVisible()
  const text = await drawer.locator('.content-block').first().innerText()
  expect(text.trim().length).toBeGreaterThan(0)
  return text
}

/**
 * 用 ai 虚拟环境的 Python（pypdf 依赖）从下载文件提取纯文本。
 * 环境里 python 不可用时给出明确提示，不静默跳过语义断言。
 */
export function extractExportText(downloadPath: string, format: 'docx' | 'pdf'): string {
  const python = process.env.E2E_PYTHON ?? (existsSync(AI_VENV_PYTHON)
    ? AI_VENV_PYTHON
    : AI_VENV_PYTHON_POSIX)
  const script = path.join(E2E_DIR, 'export-text.py')
  try {
    return execFileSync(python, [script, downloadPath, format], {
      encoding: 'utf8',
      maxBuffer: 10 * 1024 * 1024
    })
  } catch (error) {
    const detail = error instanceof Error ? error.message : String(error)
    throw new Error(
      `导出文件文本提取失败（需要 ai/.venv 的 python + pypdf，或设置 E2E_PYTHON）：${detail}`
    )
  }
}

/** 规范比对文本：去掉所有空白，规避 PDF 折行与 DOCX 段落换行的差异。 */
export function normalizeForCompare(text: string): string {
  return text.replace(/\s+/g, '')
}

/** 从下载事件读取字节（保留 await download.path() 的正确用法）。 */
export function readDownloadBytes(downloadPath: string): Buffer {
  return readFileSync(downloadPath)
}

/** 轮询等待 mock 服务就绪（E2E 夹具自带，不依赖外部进程）。 */
export async function waitForService(url: string, timeoutMs = 10_000): Promise<void> {
  const deadline = Date.now() + timeoutMs
  while (Date.now() < deadline) {
    try {
      const response = await fetch(url)
      if (response.ok) return
    } catch {
      // 尚未监听，继续轮询
    }
    await new Promise((resolve) => setTimeout(resolve, 200))
  }
  throw new Error(`服务未在 ${timeoutMs}ms 内就绪：${url}`)
}

/** 用 API 登录拿 access token，供 E2E 清理（如删除 BYOK 凭据）使用。 */
export async function apiAccessToken(): Promise<string> {
  const { email, password } = requireCredentials()
  const base = process.env.E2E_API_TARGET ?? 'http://127.0.0.1:8081'
  const response = await fetch(`${base}/api/v1/auth/sessions`, {
    method: 'POST',
    headers: { 'Content-Type': 'application/json' },
    body: JSON.stringify({ email, password })
  })
  if (!response.ok) {
    throw new Error(`E2E 清理登录失败：HTTP ${response.status}`)
  }
  const body = (await response.json()) as { data?: { accessToken?: string } }
  const token = body.data?.accessToken
  if (!token) {
    throw new Error('E2E 清理登录响应缺少 accessToken')
  }
  return token
}
