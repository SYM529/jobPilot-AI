import { expect, test } from '@playwright/test'
import { collectPageErrors, loginWithUi } from './support'

test.describe('职位管理：JD 网页链接导入（真实后端，只读）', () => {
  test('公开职位源（RemoteOK）卡片可见；空关键词不可搜索（不发外部请求）', async ({ page }) => {
    const errors = collectPageErrors(page)
    await loginWithUi(page, '/jobs')

    await expect(page.getByText('从公开职位源找职位（RemoteOK）')).toBeVisible()
    const searchButton = page.getByRole('button', { name: '搜索职位' })
    await expect(searchButton).toBeDisabled()

    await page.getByPlaceholder(/关键词，如 java/).fill('java')
    await expect(searchButton).toBeEnabled()

    expect(errors).toEqual([])
  })

  test('新增职位表单含链接导入入口；抓取内网地址被拒绝且不填充 JD', async ({ page }) => {
    const errors = collectPageErrors(page)
    await loginWithUi(page, '/jobs')

    await page.getByRole('button', { name: '新增职位' }).click()
    await expect(page.getByText('或从网页链接导入 JD（可选）')).toBeVisible()

    const urlInput = page.getByPlaceholder('https://…（公开职位页）')
    await urlInput.fill('http://127.0.0.1:8081/api/v1/ready')
    await page.getByRole('button', { name: '抓取', exact: true }).click()

    // 服务端 SSRF 防护：内网/本机地址明确拒绝（40001 → 前端展示）
    await expect(page.getByText('不允许访问内网或本机地址')).toBeVisible()
    // 未抓取到任何正文：JD 文本框保持为空
    await expect(page.getByPlaceholder('粘贴完整 JD，或从文件导入')).toHaveValue('')

    expect(errors).toEqual([])
  })

  test('非 http(s) 协议被客户端或服务端拒绝', async ({ page }) => {
    const errors = collectPageErrors(page)
    await loginWithUi(page, '/jobs')

    await page.getByRole('button', { name: '新增职位' }).click()
    const urlInput = page.getByPlaceholder('https://…（公开职位页）')
    await urlInput.fill('file:///etc/passwd')

    // 服务端拒绝非 http(s) 协议，明确提示且不填充 JD
    await page.getByRole('button', { name: '抓取', exact: true }).click()
    await expect(page.getByText('仅支持 http 或 https 链接')).toBeVisible()
    await expect(page.getByPlaceholder('粘贴完整 JD，或从文件导入')).toHaveValue('')

    expect(errors).toEqual([])
  })
})
