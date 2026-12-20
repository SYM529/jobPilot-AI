import { beforeEach, describe, expect, it, vi } from 'vitest'
import { flushPromises, mount, type DOMWrapper, type VueWrapper } from '@vue/test-utils'
import ElementPlus from 'element-plus'

import { ApiError } from '../../api/errors'
import type { ApprovalAuditEntry, ApprovalView } from '../../api/approvals'
import type { ApplicationVersionView } from '../../api/applications'

/**
 * ApprovalPanel 组件级单测（P2-5 扩展）。
 *
 * 覆盖：当前版本指针判定（不回退最大 versionNo）；有效批准禁用批准按钮；
 * 旧批准被新版本取代的顶部提示与「可授权」列；空态与无当前版本态；
 * 批准成功/失败（无乐观更新、错误码文案映射、emit changed、刷新列表）；
 * 内存模式未持久化警告与成功文案差异；撤销成功/失败；
 * 列表加载失败不伪装空态、刷新失败保留既有列表；审计抽屉成功/失败/空态；
 * 全程无「消费审批」入口。
 * API 模块部分替身（保留纯文案映射函数），不打网络。
 */

const mocks = vi.hoisted(() => ({
  listApprovals: vi.fn(),
  approveVersion: vi.fn(),
  voidApproval: vi.fn(),
  listApprovalAudit: vi.fn()
}))

vi.mock('../../api/approvals', async (importOriginal) => {
  const actual = await importOriginal<typeof import('../../api/approvals')>()
  return {
    ...actual,
    listApprovals: mocks.listApprovals,
    approveVersion: mocks.approveVersion,
    voidApproval: mocks.voidApproval,
    listApprovalAudit: mocks.listApprovalAudit
  }
})

import ApprovalPanel from '../ApprovalPanel.vue'

const VERSION_V1: ApplicationVersionView = {
  id: 5,
  applicationId: 3,
  versionNo: 1,
  kind: 'resume',
  cause: 'create',
  content: '旧版内容',
  contentHash: 'a'.repeat(64),
  generator: null,
  createdAt: '2026-12-10T10:00:00'
}
const VERSION_V4: ApplicationVersionView = {
  id: 7,
  applicationId: 3,
  versionNo: 4,
  kind: 'resume',
  cause: 'regenerate',
  content: '新版内容',
  contentHash: 'b'.repeat(64),
  generator: 'jd-tailored-v1',
  createdAt: '2026-12-15T10:00:00'
}

function approval(overrides: Partial<ApprovalView> & Pick<ApprovalView, 'id'>): ApprovalView {
  return {
    applicationId: 3,
    applicationVersionId: 7,
    contentType: 'resume',
    versionNo: 4,
    contentHash: 'b'.repeat(64),
    status: 'approved',
    approvedAt: '2026-12-15T11:00:00',
    consumedAt: null,
    expiresAt: null,
    createdAt: '2026-12-15T11:00:00',
    persistence: 'database',
    reliable: true,
    notice: '',
    ...overrides
  }
}

const APPROVED_CURRENT = approval({ id: 9 })
const APPROVED_OLD = approval({
  id: 8,
  applicationVersionId: 5,
  versionNo: 1,
  contentHash: 'a'.repeat(64),
  approvedAt: '2026-12-10T12:00:00',
  expiresAt: '2026-12-20T00:00:00'
})
const VOIDED_CURRENT = approval({ id: 9, status: 'voided' })

function buttonByText(root: VueWrapper | DOMWrapper<Element>, label: string) {
  const button = root.findAll('button').find((item) => item.text().trim() === label)
  if (!button) {
    throw new Error(`未找到按钮：${label}`)
  }
  return button
}

function approveButton(root: VueWrapper) {
  const button = root
    .findAll('button')
    .find((item) => item.text().trim().startsWith('批准当前版本'))
  if (!button) {
    throw new Error('未找到批准按钮')
  }
  return button
}

interface PanelOverrides {
  versions?: ApplicationVersionView[]
  kind?: string
  currentVersionId?: number | null
  persistenceMode?: string
}

async function mountPanel(overrides: PanelOverrides = {}): Promise<VueWrapper> {
  const wrapper = mount(ApprovalPanel, {
    props: {
      applicationId: 3,
      versions: overrides.versions ?? [VERSION_V1, VERSION_V4],
      kind: overrides.kind ?? 'resume',
      currentVersionId:
        overrides.currentVersionId === undefined ? 7 : overrides.currentVersionId,
      persistenceMode: overrides.persistenceMode ?? 'jdbc'
    },
    global: { plugins: [ElementPlus] }
  })
  await flushPromises()
  return wrapper
}

describe('ApprovalPanel（组件）', () => {
  beforeEach(() => {
    vi.clearAllMocks()
    mocks.listApprovals.mockResolvedValue([])
    mocks.approveVersion.mockResolvedValue(APPROVED_CURRENT)
    mocks.voidApproval.mockResolvedValue(VOIDED_CURRENT)
    mocks.listApprovalAudit.mockResolvedValue([])
  })

  it('加载成功（当前版本已批准）：禁用批准、标记当前/旧版本、展示被取代提示与可授权列', async () => {
    mocks.listApprovals.mockResolvedValue([APPROVED_CURRENT, APPROVED_OLD])
    const wrapper = await mountPanel()
    const text = wrapper.text()

    expect(mocks.listApprovals).toHaveBeenCalledWith(3)
    expect(text).toContain('人工审批（当前材料类型：简历材料）')
    // 当前版本指针给定 v4
    expect(text).toContain('v4（简历材料）· 版本 ID #7 · 哈希 bbbbbbbbbbbb…')

    // 当前版本已有有效批准 → 批准按钮禁用
    const approve = approveButton(wrapper)
    expect(approve.text().trim()).toBe('批准当前版本 v4')
    expect(approve.attributes('disabled')).toBeDefined()

    // 行内：当前/旧版本、状态、哈希、有效期、可授权性
    expect(text).toContain('已批准')
    expect(text).toContain('当前')
    expect(text).toContain('旧版本')
    expect(text).toContain('aaaaaaaaaaaa…')
    expect(text).toContain('不自动过期')
    expect(text).toContain(new Date('2026-12-20T00:00:00').toLocaleString())
    expect(text).toContain('是（与当前版本一致）')
    expect(text).toContain('否：已被当前版本取代')

    // 旧批准（v1 < 当前 v4）提示
    expect(text).toContain('有 1 条批准已绑定在旧版本上')
    expect(text).toContain('旧审批不能授权新版本——请在确认新内容后重新批准当前版本。')

    // jdbc 正常模式不显示未持久化警告
    expect(text).not.toContain('当前审批未持久化')

    // 硬性边界：不存在「消费审批」入口；仅已批准行有撤销按钮
    expect(wrapper.findAll('button').some((b) => b.text().includes('消费'))).toBe(false)
    expect(wrapper.findAll('button').filter((b) => b.text().trim() === '撤销').length).toBe(2)
  })

  it('当前版本指针为空或不在版本列表中：禁用批准且不回退到最大版本号', async () => {
    mocks.listApprovals.mockResolvedValue([APPROVED_OLD])

    const emptyPointer = await mountPanel({ currentVersionId: null })
    expect(emptyPointer.text()).toContain('该材料类型还没有服务端确认的当前版本，无法审批')
    expect(emptyPointer.text()).not.toContain('批准当前版本 v')
    expect(approveButton(emptyPointer).attributes('disabled')).toBeDefined()
    expect(emptyPointer.text()).not.toContain('是（与当前版本一致）')

    // 指针指向不存在的版本 id：同样不猜测
    const missingPointer = await mountPanel({ currentVersionId: 999 })
    expect(missingPointer.text()).toContain('该材料类型还没有服务端确认的当前版本，无法审批')
    expect(approveButton(missingPointer).attributes('disabled')).toBeDefined()
    expect(missingPointer.text()).not.toContain('是（与当前版本一致）')
    expect(missingPointer.text()).toContain('否：已被当前版本取代')
  })

  it('当前版本正文为空（或仅空白）：禁用批准按钮并提示先填写正文', async () => {
    const blankVersion: ApplicationVersionView = { ...VERSION_V4, content: '   ' }
    const wrapper = await mountPanel({ versions: [VERSION_V1, blankVersion] })
    const text = wrapper.text()

    expect(approveButton(wrapper).attributes('disabled')).toBeDefined()
    expect(text).toContain('当前版本正文为空，不能批准')
    expect(text).toContain('请先生成草稿或填写正文并保存为新版本，再对当前版本发起批准。')
  })

  it('无审批记录：展示空态与说明，批准当前版本成功（调用接口、刷新列表、emit changed）', async () => {
    mocks.listApprovals.mockResolvedValueOnce([]).mockResolvedValueOnce([APPROVED_CURRENT])
    const wrapper = await mountPanel()
    const text = wrapper.text()

    expect(text).toContain('还没有审批记录')
    expect(text).toContain('审批只记录你的确认，不会触发任何投递或发送')
    expect(wrapper.findAll('button').some((b) => b.text().includes('消费'))).toBe(false)

    const approve = approveButton(wrapper)
    expect(approve.attributes('disabled')).toBeUndefined()
    await approve.trigger('click')
    // 连点防护：处理中再次点击不会重复请求
    await approve.trigger('click')
    await flushPromises()

    expect(mocks.approveVersion).toHaveBeenCalledTimes(1)
    expect(mocks.approveVersion).toHaveBeenCalledWith(3, 7)
    expect(mocks.listApprovals).toHaveBeenCalledTimes(2)
    expect(wrapper.emitted('changed')).toHaveLength(1)
    expect(wrapper.text()).toContain(
      '已批准 v4（简历材料）。审批记录已持久化到数据库；批准不等于已投递。'
    )
    // 服务端返回的审批记录写入列表（无乐观更新：仅以返回结果刷新）
    expect(wrapper.text()).toContain('已批准')
    expect(approveButton(wrapper).attributes('disabled')).toBeDefined()
  })

  it('批准失败：错误码映射为可读文案，不乐观更新、不刷新列表、不 emit', async () => {
    mocks.listApprovals.mockResolvedValue([])
    mocks.approveVersion.mockRejectedValue(
      new ApiError({
        kind: 'business',
        message: 'stale approval',
        code: 42210,
        httpStatus: 422
      })
    )
    const wrapper = await mountPanel()

    await approveButton(wrapper).trigger('click')
    await flushPromises()

    const text = wrapper.text()
    expect(text).toContain('已有更新的材料版本，旧审批不能授权当前材料')
    expect(mocks.listApprovals).toHaveBeenCalledTimes(1)
    expect(wrapper.emitted('changed')).toBeUndefined()
    // 没有伪造的新版本批准行；按钮恢复可点击
    expect(text).toContain('还没有审批记录')
    expect(approveButton(wrapper).attributes('disabled')).toBeUndefined()
  })

  it('内存模式批准：成功文案提示未落库，并展示未持久化警告', async () => {
    const memoryApproval = approval({ id: 9, persistence: 'in_memory', reliable: false })
    mocks.listApprovals.mockResolvedValueOnce([]).mockResolvedValueOnce([memoryApproval])
    mocks.approveVersion.mockResolvedValue(memoryApproval)

    const wrapper = await mountPanel({ persistenceMode: 'memory' })
    await approveButton(wrapper).trigger('click')
    await flushPromises()
    const text = wrapper.text()

    expect(text).toContain('已批准 v4（简历材料）。注意：批准不等于已投递，且记录保存在服务内存中。')
    expect(text).toContain('当前审批未持久化：只保存在服务进程内存中')
    expect(text).toContain('服务重启后可能全部丢失')
    expect(text).toContain('不能作为真实投递的可靠授权依据')
    expect(text).toContain('批准不等于已投递')
  })

  it('撤销批准：调用撤销接口、刷新列表、emit changed、已作废行不再提供撤销', async () => {
    mocks.listApprovals.mockResolvedValueOnce([APPROVED_CURRENT]).mockResolvedValueOnce([VOIDED_CURRENT])
    mocks.voidApproval.mockResolvedValue(VOIDED_CURRENT)
    const wrapper = await mountPanel()

    await buttonByText(wrapper, '撤销').trigger('click')
    await flushPromises()

    expect(mocks.voidApproval).toHaveBeenCalledWith(9)
    expect(mocks.listApprovals).toHaveBeenCalledTimes(2)
    expect(wrapper.emitted('changed')).toHaveLength(1)
    const text = wrapper.text()
    expect(text).toContain('已撤销 v4 的批准')
    expect(text).toContain('已作废')
    expect(text).toContain('—（非有效批准）')
    expect(wrapper.findAll('button').some((b) => b.text().trim() === '撤销')).toBe(false)
    // 已作废 → 当前版本无有效批准，可再次批准
    expect(approveButton(wrapper).attributes('disabled')).toBeUndefined()
  })

  it('撤销失败：错误码映射文案，不刷新列表、不 emit changed', async () => {
    mocks.listApprovals.mockResolvedValue([APPROVED_CURRENT])
    mocks.voidApproval.mockRejectedValue(
      new ApiError({
        kind: 'business',
        message: 'already voided',
        code: 40910,
        httpStatus: 409
      })
    )
    const wrapper = await mountPanel()

    await buttonByText(wrapper, '撤销').trigger('click')
    await flushPromises()

    expect(wrapper.text()).toContain('该审批已消费或已作废，不能重复使用')
    expect(mocks.listApprovals).toHaveBeenCalledTimes(1)
    expect(wrapper.emitted('changed')).toBeUndefined()
    // 仍保持服务器返回的原状态（已批准 + 撤销按钮）
    expect(wrapper.findAll('button').filter((b) => b.text().trim() === '撤销').length).toBe(1)
  })

  it('列表加载失败：展示错误且不伪装成空态；点击刷新成功后恢复', async () => {
    mocks.listApprovals
      .mockRejectedValueOnce(
        new ApiError({ kind: 'http', message: '审批服务暂时不可用', code: 50006, httpStatus: 500 })
      )
      .mockResolvedValueOnce([APPROVED_CURRENT])
    const wrapper = await mountPanel()
    let text = wrapper.text()

    expect(text).toContain('审批列表加载失败')
    expect(text).toContain('审批服务暂时不可用')
    expect(text).not.toContain('还没有审批记录')

    await buttonByText(wrapper, '刷新').trigger('click')
    await flushPromises()
    text = wrapper.text()
    expect(text).not.toContain('审批列表加载失败')
    expect(text).toContain('已批准')
    expect(mocks.listApprovals).toHaveBeenCalledTimes(2)
  })

  it('刷新失败：保留已有审批列表并展示错误，不清空成「没有审批记录」', async () => {
    mocks.listApprovals
      .mockResolvedValueOnce([APPROVED_CURRENT])
      .mockRejectedValueOnce(
        new ApiError({ kind: 'http', message: '刷新失败请重试', code: 50007, httpStatus: 500 })
      )
    const wrapper = await mountPanel()
    expect(wrapper.text()).toContain('已批准')

    await buttonByText(wrapper, '刷新').trigger('click')
    await flushPromises()
    const text = wrapper.text()

    expect(text).toContain('审批列表加载失败')
    expect(text).toContain('刷新失败请重试')
    expect(text).toContain('已批准')
    expect(text).not.toContain('还没有审批记录')
    expect(wrapper.findAll('button').filter((b) => b.text().trim() === '撤销').length).toBe(1)
  })

  it('审计弹窗：加载并展示动作/时间/原因/哈希截断，顶部展示审批元信息', async () => {
    mocks.listApprovals.mockResolvedValue([APPROVED_CURRENT])
    const entries: ApprovalAuditEntry[] = [
      {
        sequence: 1,
        action: 'approval_request',
        entityType: 'application_version',
        entityId: 7,
        contentHash: 'b'.repeat(64),
        at: '2026-12-15T11:00:00',
        reason: null
      },
      {
        sequence: 2,
        action: 'approval_void',
        entityType: 'approval',
        entityId: 9,
        contentHash: null,
        at: '2026-12-15T12:00:00',
        reason: '用户撤销'
      }
    ]
    mocks.listApprovalAudit.mockResolvedValue(entries)
    const wrapper = await mountPanel()

    await buttonByText(wrapper, '审计').trigger('click')
    await flushPromises()

    expect(mocks.listApprovalAudit).toHaveBeenCalledWith(9)
    const text = wrapper.text()
    expect(text).toContain('审批 #9 · 绑定 v4 · 哈希 bbbbbbbbbbbb…')
    expect(text).toContain('发起批准')
    expect(text).toContain('作废/撤销')
    expect(text).toContain('用户撤销')
    expect(text).toContain(new Date('2026-12-15T11:00:00').toLocaleString())
    expect(text).toContain(new Date('2026-12-15T12:00:00').toLocaleString())
  })

  it('审计弹窗：空记录显示空态；加载失败展示错误文案', async () => {
    mocks.listApprovals.mockResolvedValue([APPROVED_CURRENT])
    mocks.listApprovalAudit.mockResolvedValueOnce([])
    const wrapper = await mountPanel()

    await buttonByText(wrapper, '审计').trigger('click')
    await flushPromises()
    expect(wrapper.text()).toContain('没有审计记录')

    mocks.listApprovalAudit.mockRejectedValue(
      new ApiError({ kind: 'http', message: '审计服务暂时不可用', code: 50008, httpStatus: 500 })
    )
    await buttonByText(wrapper, '审计').trigger('click')
    await flushPromises()
    expect(wrapper.text()).toContain('审计服务暂时不可用')
  })
})
