import { expect, test } from '@playwright/test'
import { collectPageErrors, loginWithUi } from './support'

test.describe('投递记录：跟进提醒与结果复盘（真实后端，只读）', () => {
  test('卡片展示服务端真实统计，且不出现加载失败', async ({ page }) => {
    const errors = collectPageErrors(page)
    await loginWithUi(page, '/applications')

    const card = page.locator('.el-card').filter({ hasText: '跟进提醒与结果复盘' })
    await expect(card).toBeVisible()
    await expect(page.getByText(/跟进提醒与结果复盘（\d+ 条提醒）/)).toBeVisible()
    await expect(
      card.getByText(/申请 \d+ · 进行中 \d+ · 已完成 \d+ · 失败 \d+ · 已撤回 \d+/)
    ).toBeVisible()
    // 有提醒则给「看详情」，无提醒则显示空态——不出现加载失败提示
    await expect(card).toContainText(/(看详情|暂无需要跟进的申请)/)
    await expect(card.locator('.el-alert')).toHaveCount(0)

    expect(errors).toEqual([])
  })
})
