import { expect, type Page } from '@playwright/test'
import { requireCredentials } from './env'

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
