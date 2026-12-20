import { expect, test } from '@playwright/test'
import { collectPageErrors, loginWithUi } from './support'

test.describe('认证流程（真实后端）', () => {
  test('未登录访问受保护页 → 跳转登录并保留 redirect', async ({ page }) => {
    const errors = collectPageErrors(page)

    await page.goto('/applications')
    await expect(page).toHaveURL(/\/login\?redirect=(%2F|\/)applications/)
    await expect(page.getByText('登录 JobPilot AI')).toBeVisible()
    // 受保护内容不应在未登录时渲染
    await expect(page.getByText('跟进提醒与结果复盘')).toHaveCount(0)

    expect(errors).toEqual([])
  })

  test('UI 登录 → 进入申请与材料；凭据不落 localStorage，refresh cookie 不可被 JS 读取', async ({
    page
  }) => {
    const errors = collectPageErrors(page)

    await loginWithUi(page, '/applications')
    await expect(page.getByRole('heading', { name: '申请与材料' })).toBeVisible()

    const storage = await page.evaluate(() => ({
      localKeys: Object.keys(localStorage),
      localValues: Object.values(localStorage),
      cookie: document.cookie
    }))
    // localStorage 只允许非凭据的幂等键 jobpilot:rotation.key；令牌/密码不得落本地存储
    expect(storage.localKeys.filter((key) => !key.startsWith('jobpilot:rotation.'))).toEqual([])
    expect(storage.localValues.join('\n')).not.toMatch(/accessToken|password|eyJ/i)
    expect(storage.cookie).not.toContain('jp_refresh')

    expect(errors).toEqual([])
  })

  test('退出登录 → 回到未登录态，再次访问受保护页被要求重新登录', async ({ page }) => {
    const errors = collectPageErrors(page)

    await loginWithUi(page, '/applications')
    await page.getByRole('button', { name: '退出登录' }).click()
    await expect(page.getByRole('button', { name: '登录', exact: true })).toBeVisible()

    await page.goto('/applications')
    await expect(page).toHaveURL(/\/login/)

    expect(errors).toEqual([])
  })
})
