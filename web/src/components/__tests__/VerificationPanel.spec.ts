import { beforeEach, describe, expect, it, vi } from 'vitest'
import { flushPromises, mount, type VueWrapper } from '@vue/test-utils'
import { nextTick } from 'vue'
import ElementPlus from 'element-plus'

import { ApiError } from '../../api/errors'
import type { VerificationReport } from '../../api/applications'

/**
 * VerificationPanel 组件级单测（P2-5 扩展）。
 *
 * 覆盖：三态 passed / needs_review / failed 的标签、提示与状态说明；
 * 程序检查（阻断性错误 / 提示 / 无引用事实行 / 无问题）；语义审查模式
 * （STRUCTURAL_ONLY vs LLM）、状态文案与问题表格；版本元信息与哈希/时间；
 * 加载中态；重新核验刷新；versionId 变化自动重新加载；失败展示真实错误
 * （含非 ApiError 兜底）且不伪装成未核验/无问题；错误后重新核验恢复。
 * 仅替换 getVersionVerification，其余纯展示函数保留真实实现；不打网络。
 */

const mocks = vi.hoisted(() => ({
  getVersionVerification: vi.fn()
}))

vi.mock('../../api/applications', async (importOriginal) => {
  const actual = await importOriginal<typeof import('../../api/applications')>()
  return { ...actual, getVersionVerification: mocks.getVersionVerification }
})

import VerificationPanel from '../VerificationPanel.vue'

function report(overrides: Partial<VerificationReport> = {}): VerificationReport {
  return {
    status: 'passed',
    applicationId: 3,
    versionId: 7,
    versionNo: 4,
    kind: 'resume',
    contentHash: 'b'.repeat(64),
    programCheck: { errors: [], warnings: [], unverifiedTokens: [] },
    semanticReview: {
      mode: 'STRUCTURAL_ONLY',
      status: 'CLEAN',
      issues: [],
      note: '未开启大模型语义审查，当前为结构替代检查。'
    },
    verifiedAt: '2026-12-19T10:00:00',
    ...overrides
  }
}

function buttonByText(wrapper: VueWrapper, label: string) {
  const button = wrapper.findAll('button').find((item) => item.text().trim() === label)
  if (!button) {
    throw new Error(`未找到按钮：${label}`)
  }
  return button
}

async function mountPanel(props: {
  applicationId?: number
  versionId?: number
  versionNo?: number
  kind?: string
} = {}): Promise<VueWrapper> {
  const wrapper = mount(VerificationPanel, {
    props: {
      applicationId: props.applicationId ?? 3,
      versionId: props.versionId ?? 7,
      versionNo: props.versionNo ?? 4,
      kind: props.kind ?? 'resume'
    },
    global: { plugins: [ElementPlus] }
  })
  await flushPromises()
  return wrapper
}

describe('VerificationPanel（组件）', () => {
  beforeEach(() => {
    vi.clearAllMocks()
    mocks.getVersionVerification.mockResolvedValue(report())
  })

  it('passed + 无程序问题 + STRUCTURAL_ONLY：展示三态结果、元信息与边界声明', async () => {
    const wrapper = await mountPanel()
    const text = wrapper.text()

    expect(mocks.getVersionVerification).toHaveBeenCalledWith(3, 7)
    expect(text).toContain('已通过（passed）')
    expect(text).toContain('v4 · 简历材料')
    expect(text).toContain('内容哈希 bbbbbbbbbbbbbbbb…')
    expect(text).toContain('核验时间 ' + new Date('2026-12-19T10:00:00').toLocaleString())
    expect(text).toContain('程序检查无阻断错误，语义审查无必须修复项，且没有无引用事实行。')

    expect(text).toContain('程序检查（确定性代码）')
    expect(text).toContain('程序检查未发现问题')

    // 语义审查：结构替代模式 + CLEAN 文案 + 说明
    expect(text).toContain('语义审查')
    expect(text).toContain('未发现问题')
    expect(text).toContain('结构替代模式（LLM 未接入）')
    expect(text).toContain('未开启大模型语义审查，当前为结构替代检查。')

    // 无问题表格；有明确边界声明
    expect(wrapper.find('.el-table').exists()).toBe(false)
    expect(text).toContain('核验按需计算、不持久化；正文或事实变化后需要重新核验。')
    expect(text).toContain('核验 ≠ 审批：passed 也不代表已批准或已投递。')
  })

  it('needs_review：展示提示与无引用事实行分组，语义审查为 LLM + UNCERTAIN', async () => {
    mocks.getVersionVerification.mockResolvedValue(
      report({
        status: 'needs_review',
        programCheck: {
          errors: [],
          warnings: ['发现占位符：TODO'],
          unverifiedTokens: ['负责 30% 增长']
        },
        semanticReview: {
          mode: 'LLM',
          status: 'UNCERTAIN',
          issues: [],
          note: '语义审查无法确定个别表述是否夸大。'
        }
      })
    )
    const wrapper = await mountPanel()
    const text = wrapper.text()

    expect(text).toContain('需人工审核（needs_review）')
    expect(text).toContain(
      '存在无法自动确认的内容（无引用事实行 / 占位 / 语义不确定），请人工核对后再审批。'
    )

    expect(text).not.toContain('程序检查未发现问题')
    expect(text).not.toContain('阻断性错误')
    expect(text).toContain('提示（1）')
    expect(text).toContain('发现占位符：TODO')
    expect(text).toContain('无引用事实行（1）')
    expect(text).toContain('负责 30% 增长')

    expect(text).toContain('无法判断')
    expect(text).toContain('LLM 语义审查')
    expect(text).toContain('语义审查无法确定个别表述是否夸大。')
    expect(wrapper.find('.el-table').exists()).toBe(false)
  })

  it('failed：展示阻断性错误、语义审查 MUST_FIX 与问题明细表格', async () => {
    mocks.getVersionVerification.mockResolvedValue(
      report({
        status: 'failed',
        programCheck: {
          errors: ['引用的事实不存在：c_missing'],
          warnings: [],
          unverifiedTokens: []
        },
        semanticReview: {
          mode: 'LLM',
          status: 'MUST_FIX',
          issues: [
            {
              location: '第 2 行',
              problem: '原文被改写',
              severity: 'high',
              fix: '恢复事实原文'
            }
          ],
          note: '存在必须修复的问题。'
        }
      })
    )
    const wrapper = await mountPanel()
    const text = wrapper.text()

    expect(text).toContain('未通过（failed）')
    expect(text).toContain(
      '存在可证实的错误（引用失效、原文被改写、数字不一致等），建议重新生成或修正后再次核验。'
    )

    expect(text).toContain('阻断性错误（1）')
    expect(text).toContain('引用的事实不存在：c_missing')
    expect(text).not.toContain('提示（')
    expect(text).not.toContain('无引用事实行（')

    expect(text).toContain('必须修复')
    expect(text).toContain('LLM 语义审查')
    expect(wrapper.find('.el-table').exists()).toBe(true)
    expect(text).toContain('位置')
    expect(text).toContain('严重度')
    expect(text).toContain('建议修复')
    expect(text).toContain('第 2 行')
    expect(text).toContain('原文被改写')
    expect(text).toContain('high')
    expect(text).toContain('恢复事实原文')
  })

  it('加载中：显示未核验标签与按钮 loading，不提前渲染未核验空态；完成后展示报告', async () => {
    let resolveReport: (value: VerificationReport) => void = () => {}
    mocks.getVersionVerification.mockReturnValue(
      new Promise<VerificationReport>((resolve) => {
        resolveReport = resolve
      })
    )
    const wrapper = await mountPanel()
    await nextTick()

    expect(wrapper.text()).toContain('未核验')
    expect(wrapper.text()).toContain('重新核验')
    expect(wrapper.text()).not.toContain('尚未核验')
    expect(wrapper.text()).not.toContain('程序检查（确定性代码）')
    expect(buttonByText(wrapper, '重新核验').classes()).toContain('is-loading')

    resolveReport(report())
    await flushPromises()

    expect(wrapper.text()).toContain('已通过（passed）')
    expect(buttonByText(wrapper, '重新核验').classes()).not.toContain('is-loading')
  })

  it('重新核验：再次请求并更新为最新结果', async () => {
    mocks.getVersionVerification
      .mockResolvedValueOnce(
        report({
          status: 'needs_review',
          programCheck: { errors: [], warnings: ['占位符'], unverifiedTokens: [] }
        })
      )
      .mockResolvedValueOnce(report())
    const wrapper = await mountPanel()
    expect(wrapper.text()).toContain('需人工审核（needs_review）')

    await buttonByText(wrapper, '重新核验').trigger('click')
    await flushPromises()

    expect(mocks.getVersionVerification).toHaveBeenCalledTimes(2)
    expect(mocks.getVersionVerification).toHaveBeenLastCalledWith(3, 7)
    const text = wrapper.text()
    expect(text).toContain('已通过（passed）')
    expect(text).toContain('程序检查未发现问题')
    expect(text).not.toContain('占位符')
  })

  it('versionId 变化：自动重新加载新版本核验并更新元信息', async () => {
    mocks.getVersionVerification
      .mockResolvedValueOnce(report())
      .mockResolvedValueOnce(
        report({
          status: 'failed',
          versionId: 8,
          versionNo: 5,
          contentHash: 'c'.repeat(64),
          programCheck: { errors: ['引用失效'], warnings: [], unverifiedTokens: [] }
        })
      )
    const wrapper = await mountPanel()
    expect(wrapper.text()).toContain('已通过（passed）')

    await wrapper.setProps({ versionId: 8, versionNo: 5 })
    await flushPromises()

    expect(mocks.getVersionVerification).toHaveBeenLastCalledWith(3, 8)
    const text = wrapper.text()
    expect(text).toContain('v5 · 简历材料')
    expect(text).toContain('内容哈希 cccccccccccccccc…')
    expect(text).toContain('未通过（failed）')
    expect(text).toContain('引用失效')
  })

  it('加载失败：展示服务端真实错误，不伪装成未核验空态；重新核验成功后可恢复', async () => {
    mocks.getVersionVerification
      .mockRejectedValueOnce(
        new ApiError({ kind: 'http', message: '核验服务暂时不可用', code: 50012, httpStatus: 500 })
      )
      .mockResolvedValueOnce(report())
    const wrapper = await mountPanel()
    let text = wrapper.text()

    expect(text).toContain('核验失败')
    expect(text).toContain('核验服务暂时不可用')
    // 头上仍显示未核验标签，但不出现"尚未核验"空态或"无问题"结论
    expect(text).toContain('未核验')
    expect(text).not.toContain('尚未核验')
    expect(text).not.toContain('程序检查未发现问题')
    expect(text).not.toContain('已通过（passed）')

    await buttonByText(wrapper, '重新核验').trigger('click')
    await flushPromises()
    text = wrapper.text()
    expect(text).not.toContain('核验失败')
    expect(text).not.toContain('核验服务暂时不可用')
    expect(text).toContain('已通过（passed）')
  })

  it('非 ApiError 异常：展示兜底失败文案', async () => {
    mocks.getVersionVerification.mockRejectedValue(new Error('boom'))
    const wrapper = await mountPanel()

    expect(wrapper.text()).toContain('核验失败')
    expect(wrapper.text()).toContain('核验失败，请稍后重试')
  })
})
