import { beforeEach, describe, expect, it, vi } from 'vitest'
import { flushPromises, mount, type VueWrapper } from '@vue/test-utils'
import ElementPlus from 'element-plus'

import { ApiError } from '../../api/errors'

/**
 * ApplicationsView 组件级单测（P2-5 扩展）。
 *
 * 覆盖：未登录跳转；正常渲染申请列表（职位名/材料版本/审批状态/投递记录）与
 * 跟进复盘卡片；跟进/材料维度/职位名加载失败的降级展示；列表空态与失败；
 * `?createJobId=` 幂等进入详情与失败提示；`/materials` 别名标题；刷新重拉。
 * API/router/auth store 全部替身化，不打网络。
 */

const mocks = vi.hoisted(() => ({
  push: vi.fn(),
  replace: vi.fn(),
  route: { path: '/applications', query: {} as Record<string, unknown> },
  auth: { loadCurrentUser: vi.fn() },
  getAccessToken: vi.fn<() => string | null>(() => 'test-token'),
  refreshSession: vi.fn<() => Promise<boolean>>(async () => true),
  appsApi: {
    listApplications: vi.fn(),
    listMaterialsOverview: vi.fn(),
    getFollowUpReview: vi.fn(),
    ensureApplicationForJob: vi.fn()
  },
  listJobs: vi.fn()
}))

vi.mock('vue-router', () => ({
  useRoute: () => mocks.route,
  useRouter: () => ({ push: mocks.push, replace: mocks.replace })
}))
vi.mock('../../api/auth', () => ({
  getAccessToken: mocks.getAccessToken,
  refreshSession: mocks.refreshSession
}))
vi.mock('../../stores/auth', () => ({ useAuthStore: () => mocks.auth }))
vi.mock('../../api/applications', async (importOriginal) => {
  const actual = await importOriginal<typeof import('../../api/applications')>()
  return {
    ...actual,
    listApplications: mocks.appsApi.listApplications,
    listMaterialsOverview: mocks.appsApi.listMaterialsOverview,
    getFollowUpReview: mocks.appsApi.getFollowUpReview,
    ensureApplicationForJob: mocks.appsApi.ensureApplicationForJob
  }
})
vi.mock('../../api/jobs', async (importOriginal) => {
  const actual = await importOriginal<typeof import('../../api/jobs')>()
  return { ...actual, listJobs: mocks.listJobs }
})

import ApplicationsView from '../ApplicationsView.vue'

const APPLICATION = {
  id: 3,
  jobId: 14,
  resumeVersionId: 11,
  status: 'drafted',
  source: 'manual',
  createdAt: '2026-12-10T09:00:00',
  updatedAt: '2026-12-15T10:00:00'
}

const OVERVIEW = {
  applicationId: 3,
  jobId: 14,
  jobTitle: 'Java 后端工程师',
  company: '云帆数据',
  resumeVersionId: 11,
  status: 'drafted',
  source: 'manual',
  createdAt: '2026-12-10T09:00:00',
  updatedAt: '2026-12-15T10:00:00',
  latestVersionAt: '2026-12-15T10:00:00',
  appliedAt: null as string | null,
  completionSource: null as string | null,
  materials: [
    {
      kind: 'resume',
      currentVersionId: 7,
      currentVersionNo: 4,
      cause: 'create',
      generator: 'jd-tailored-v1',
      createdAt: '2026-12-15T10:00:00',
      versionCount: 4,
      approvalStatus: 'approved' as string | null,
      approvalExpired: true,
      approvalId: 9
    }
  ]
}

const FOLLOW_UP = {
  totalApplications: 3,
  byStatus: { drafted: 1, completed: 1, failed: 1 },
  activeCount: 1,
  completedCount: 1,
  failedCount: 1,
  withdrawnCount: 0,
  reminderCount: 1,
  reminders: [
    {
      applicationId: 3,
      jobId: 14,
      jobTitle: 'Java 后端工程师',
      company: '云帆数据',
      status: 'drafted',
      appliedAt: null,
      updatedAt: '2026-12-01T10:00:00',
      daysSinceUpdate: 14,
      kind: 'action_required',
      suggestion: '申请停留 14 天，请确认是否继续推进'
    }
  ],
  generatedAt: '2026-12-19T10:00:00',
  notice: '提醒仅基于当前记录派生，不主动外发通知'
}

function buttonByText(root: VueWrapper, label: string) {
  const button = root.findAll('button').find((item) => item.text().trim() === label)
  if (!button) {
    throw new Error(`未找到按钮：${label}`)
  }
  return button
}

async function mountView(): Promise<VueWrapper> {
  const wrapper = mount(ApplicationsView, { global: { plugins: [ElementPlus] } })
  await flushPromises()
  return wrapper
}

describe('ApplicationsView（组件）', () => {
  beforeEach(() => {
    vi.clearAllMocks()
    mocks.route.path = '/applications'
    mocks.route.query = {}
    mocks.getAccessToken.mockReturnValue('test-token')
    mocks.refreshSession.mockResolvedValue(true)
    mocks.auth.loadCurrentUser.mockResolvedValue(undefined)
    mocks.appsApi.listApplications.mockResolvedValue([APPLICATION])
    mocks.appsApi.listMaterialsOverview.mockResolvedValue([OVERVIEW])
    mocks.appsApi.getFollowUpReview.mockResolvedValue(FOLLOW_UP)
    mocks.listJobs.mockResolvedValue({
      items: [
        {
          id: 14,
          title: 'Java 后端工程师',
          company: '云帆数据',
          location: '上海',
          salaryText: null,
          status: 'active',
          sourcePlatform: 'manual',
          sourceUrl: null,
          createdAt: '2026-12-10T09:00:00',
          updatedAt: '2026-12-10T09:00:00'
        }
      ],
      page: 1,
      pageSize: 100,
      total: 1,
      totalPages: 1
    })
    mocks.appsApi.ensureApplicationForJob.mockResolvedValue({
      applicationId: 9,
      jobId: 14,
      status: 'drafted',
      created: false
    })
  })

  it('未登录：展示提示并可跳转登录页（带 redirect）', async () => {
    mocks.getAccessToken.mockReturnValue(null)
    mocks.refreshSession.mockResolvedValue(false)
    const wrapper = await mountView()

    expect(wrapper.text()).toContain('尚未登录')
    expect(mocks.appsApi.listApplications).not.toHaveBeenCalled()

    await buttonByText(wrapper, '去登录').trigger('click')
    expect(mocks.push).toHaveBeenCalledWith({
      name: 'login',
      query: { redirect: '/applications' }
    })
  })

  it('加载成功：渲染申请列表、材料版本/审批/投递记录与跟进复盘卡片', async () => {
    const wrapper = await mountView()
    const text = wrapper.text()

    expect(mocks.auth.loadCurrentUser).toHaveBeenCalled()
    expect(mocks.appsApi.listApplications).toHaveBeenCalled()
    expect(mocks.appsApi.listMaterialsOverview).toHaveBeenCalled()
    expect(mocks.appsApi.getFollowUpReview).toHaveBeenCalled()
    expect(mocks.listJobs).toHaveBeenCalledWith({ pageSize: 100 })

    expect(text).toContain('我的申请（1）')
    expect(text).toContain('简历材料 · v4')
    expect(text).toContain('（创建，共 4 版）')
    expect(text).toContain('已批准（已过期）')
    expect(text).toContain('未记录投递')
    expect(text).toContain('版本 #11')
    expect(text).toContain('草稿')

    expect(text).toContain('跟进提醒与结果复盘（1 条提醒）')
    expect(text).toContain('申请 3 · 进行中 1 · 已完成 1 · 失败 1 · 已撤回 0')
    expect(text).toContain('待处理')
    expect(text).toContain('Java 后端工程师（云帆数据） · 草稿 · 申请停留 14 天，请确认是否继续推进')
    expect(text).toContain('提醒仅基于当前记录派生，不主动外发通知')

    await buttonByText(wrapper, '看详情').trigger('click')
    expect(mocks.push).toHaveBeenCalledWith('/applications/3')
  })

  it('跟进复盘加载失败：单独告警，不影响申请列表', async () => {
    mocks.appsApi.getFollowUpReview.mockRejectedValue(
      new ApiError({ kind: 'http', message: '跟进复盘服务暂时不可用', code: 50301, httpStatus: 503 })
    )
    const wrapper = await mountView()
    const text = wrapper.text()

    expect(text).toContain('跟进复盘服务暂时不可用')
    expect(text).toContain('我的申请（1）')
    expect(text).toContain('草稿')
  })

  it('材料维度加载失败：告警但不隐藏列表；职位名回退到职位列表映射', async () => {
    mocks.appsApi.listMaterialsOverview.mockRejectedValue(
      new ApiError({ kind: 'http', message: '材料维度暂不可用', code: 50001, httpStatus: 500 })
    )
    const wrapper = await mountView()
    const text = wrapper.text()

    expect(text).toContain('材料维度加载失败，下列材料/审批列可能不是最新')
    expect(text).toContain('材料维度暂不可用')
    expect(text).toContain('我的申请（1）')
    // 职位名来自 listJobs 映射：公司 · 职位
    expect(text).toContain('云帆数据 · Java 后端工程师')
    expect(text).toContain('—（暂无材料版本）')
  })

  it('职位名都取不到时如实回退「职位 #id」', async () => {
    mocks.appsApi.listMaterialsOverview.mockResolvedValue([
      { ...OVERVIEW, jobTitle: null, company: null }
    ])
    mocks.listJobs.mockResolvedValue({ items: [], page: 1, pageSize: 100, total: 0, totalPages: 0 })
    const wrapper = await mountView()

    expect(wrapper.text()).toContain('职位 #14')
  })

  it('列表为空：展示空态引导', async () => {
    mocks.appsApi.listApplications.mockResolvedValue([])
    mocks.appsApi.listMaterialsOverview.mockResolvedValue([])
    const wrapper = await mountView()

    expect(wrapper.text()).toContain('我的申请（0）')
    expect(wrapper.text()).toContain('还没有申请')
    expect(wrapper.text()).toContain('去职位管理页对某个职位点「创建申请」开始')
  })

  it('申请列表加载失败：展示错误文案，不伪装成空态', async () => {
    mocks.appsApi.listApplications.mockRejectedValue(
      new ApiError({ kind: 'http', message: '申请列表暂时不可用', code: 50002, httpStatus: 500 })
    )
    const wrapper = await mountView()
    const text = wrapper.text()

    expect(text).toContain('申请列表暂时不可用')
    expect(text).not.toContain('还没有申请')
  })

  it('?createJobId=：调用幂等创建并跳转详情；失败展示提示且不跳转', async () => {
    mocks.route.query = { createJobId: '14' }
    const wrapper = await mountView()
    expect(mocks.appsApi.ensureApplicationForJob).toHaveBeenCalledWith(14)
    expect(mocks.replace).toHaveBeenCalledWith({ path: '/applications/9' })

    // 失败分支：重置后重新挂载
    vi.clearAllMocks()
    mocks.route.query = { createJobId: '15' }
    mocks.appsApi.listApplications.mockResolvedValue([APPLICATION])
    mocks.appsApi.listMaterialsOverview.mockResolvedValue([OVERVIEW])
    mocks.appsApi.getFollowUpReview.mockResolvedValue(FOLLOW_UP)
    mocks.listJobs.mockResolvedValue({ items: [], page: 1, pageSize: 100, total: 0, totalPages: 0 })
    mocks.appsApi.ensureApplicationForJob.mockRejectedValue(
      new ApiError({ kind: 'http', message: '该职位无法创建申请', code: 42204, httpStatus: 422 })
    )
    const failed = await mountView()
    expect(failed.text()).toContain('该职位无法创建申请')
    expect(mocks.replace).not.toHaveBeenCalled()
    wrapper.unmount()
  })

  it('/materials 路由：标题切换为「求职材料工作区」', async () => {
    mocks.route.path = '/materials'
    const wrapper = await mountView()
    expect(wrapper.find('.page-title').text()).toBe('求职材料工作区')
  })

  it('刷新按钮：重新拉取跟进复盘与申请列表', async () => {
    const wrapper = await mountView()
    expect(mocks.appsApi.getFollowUpReview).toHaveBeenCalledTimes(1)

    // 卡片头部的两个「刷新」按钮：第一个为跟进复盘，第二个为申请列表
    const refreshButtons = wrapper.findAll('button').filter((b) => b.text().trim() === '刷新')
    expect(refreshButtons.length).toBe(2)

    await refreshButtons[0].trigger('click')
    await flushPromises()
    expect(mocks.appsApi.getFollowUpReview).toHaveBeenCalledTimes(2)

    await refreshButtons[1].trigger('click')
    await flushPromises()
    expect(mocks.appsApi.listApplications).toHaveBeenCalledTimes(2)
  })
})
