import { expect, test } from '@playwright/test'
import {
  collectPageErrors,
  extractExportText,
  loginWithUi,
  normalizeForCompare,
  openFirstApplication,
  readCurrentVersionContent,
  readDownloadBytes
} from './support'

test.describe('申请详情：导出 / 面试准备（真实后端，只读）', () => {
  test('导出 DOCX / PDF 触发真实下载且文件有效', async ({ page }) => {
    const errors = collectPageErrors(page)
    await loginWithUi(page, '/applications')
    await openFirstApplication(page)

    // 导出 DOCX：下载事件 + 文件名 + 真实文件头（PK zip）
    const [docx] = await Promise.all([
      page.waitForEvent('download'),
      page.getByRole('button', { name: '导出 DOCX' }).click()
    ])
    expect(docx.suggestedFilename()).toMatch(/^jobpilot-resume-v\d+\.docx$/)
    const docxBytes = readDownloadBytes(await docx.path())
    expect(docxBytes.length).toBeGreaterThan(2000)
    expect(docxBytes.subarray(0, 2).toString('latin1')).toBe('PK')
    await expect(page.getByText(/已导出 v\d+ DOCX/)).toBeVisible()

    // 导出 PDF：下载事件 + 文件名 + 真实文件头（%PDF-）
    const [pdf] = await Promise.all([
      page.waitForEvent('download'),
      page.getByRole('button', { name: '导出 PDF' }).click()
    ])
    expect(pdf.suggestedFilename()).toMatch(/^jobpilot-resume-v\d+\.pdf$/)
    const pdfBytes = readDownloadBytes(await pdf.path())
    expect(pdfBytes.length).toBeGreaterThan(5000)
    expect(pdfBytes.subarray(0, 5).toString('latin1')).toBe('%PDF-')
    await expect(page.getByText(/已导出 v\d+ PDF/)).toBeVisible()

    expect(errors).toEqual([])
  })

  test('导出文件内容与当前版本正文逐字一致（DOCX 精确 / PDF 锚点）', async ({ page }) => {
    const errors = collectPageErrors(page)
    await loginWithUi(page, '/applications')
    await openFirstApplication(page)

    // 预期值：版本抽屉里服务端落库的当前版本完整正文（页面展示，不改写）
    await page.getByRole('button', { name: '查看正文' }).first().click()
    const expected = await readCurrentVersionContent(page)
    // Element Plus 抽屉关闭图标无 accessible name，用 Escape 关闭
    await page.keyboard.press('Escape')
    await expect(page.locator('.el-drawer').filter({ hasText: '材料正文（完整）' })).toBeHidden()
    const expectedNorm = normalizeForCompare(expected)

    // DOCX：逐段提取，规范空白后必须与页面正文逐字完全相同（导出只排版、不改写）
    const [docx] = await Promise.all([
      page.waitForEvent('download'),
      page.getByRole('button', { name: '导出 DOCX' }).click()
    ])
    const docxText = extractExportText(await docx.path(), 'docx')
    expect(normalizeForCompare(docxText)).toBe(expectedNorm)

    // PDF：中文字体子集 + 折行，逐字比对会因 CMap 映射细微差异失败；
    // 断言关键锚点（职位名、公司名、匹配摘要标题、事实声明）均完整出现。
    const [pdf] = await Promise.all([
      page.waitForEvent('download'),
      page.getByRole('button', { name: '导出 PDF' }).click()
    ])
    const pdfText = extractExportText(await pdf.path(), 'pdf')
    const pdfNorm = normalizeForCompare(pdfText)
    for (const anchor of ['目标职位：', '高级 Java 后端工程师', '云启科技', '【本职位匹配摘要】', '未经改写或新增事实']) {
      expect(pdfNorm).toContain(normalizeForCompare(anchor))
    }
    // PDF 也应保留正文的绝大部分字符（仅个别破折号 CMap 差异被规范化吸收）
    expect(pdfNorm.length).toBeGreaterThan(expectedNorm.length * 0.9)

    expect(errors).toEqual([])
  })

  test('面试准备弹窗：基于最新匹配与已确认事实生成题目（只读）', async ({ page }) => {
    const errors = collectPageErrors(page)
    await loginWithUi(page, '/applications')
    await openFirstApplication(page)

    await page.getByRole('button', { name: '面试准备' }).click()
    const dialog = page.locator('.el-dialog').filter({ hasText: '面试准备（基于已确认事实）' })
    await expect(dialog).toBeVisible()
    await expect(dialog.getByText(/共 \d+ 题（事实支撑 \d+ \/ 差距 \d+）/)).toBeVisible()

    // 每题都必须带「事实支撑」或「差距题」标签（规则派生，不伪造）
    const cards = dialog.locator('.prep-item')
    const count = await cards.count()
    expect(count).toBeGreaterThan(0)
    for (let i = 0; i < count; i += 1) {
      expect(await cards.nth(i).innerText()).toMatch(/(事实支撑|差距题)/)
    }
    // 只读声明：不改写事实/材料
    await expect(dialog.getByText(/不改写事实、不新增事实、不修改任何材料与状态/)).toBeVisible()

    expect(errors).toEqual([])
  })
})
