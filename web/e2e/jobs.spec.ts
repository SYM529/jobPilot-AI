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

  test('公开网页链接抓取成功：真实正文填入 JD、来源链接自动填充（只读，不保存职位）', async ({
    page
  }) => {
    const errors = collectPageErrors(page)
    await loginWithUi(page, '/jobs')

    await page.getByRole('button', { name: '新增职位' }).click()
    await page.getByPlaceholder('https://…（公开职位页）').fill('https://example.com')
    await page.getByRole('button', { name: '抓取', exact: true }).click()

    // 服务端真实抓取公开网页正文（example.com 为 IANA 文档域名，稳定可达）
    await expect(page.getByText(/已从链接提取 \d+ 个字符，请核对后保存/)).toBeVisible({
      timeout: 20_000
    })
    const jdText = await page.getByPlaceholder('粘贴完整 JD，或从文件导入').inputValue()
    expect(jdText.length).toBeGreaterThan(30)
    expect(jdText).toContain('This domain is for use in documentation examples')
    // 来源链接自动填充为抓取 URL
    const sourceUrl = await page.locator('.el-form-item').filter({ hasText: '来源链接' })
      .locator('input').first().inputValue()
    expect(sourceUrl).toBe('https://example.com')

    // 边界：只提取不创建职位——不点「保存职位」，列表中也没有刚填的职位名
    await expect(page.getByText('保存成功')).toHaveCount(0)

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
