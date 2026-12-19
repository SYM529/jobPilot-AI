import { beforeEach, describe, expect, it, vi } from 'vitest'
import { flushPromises, mount, type DOMWrapper, type VueWrapper } from '@vue/test-utils'
import { nextTick } from 'vue'
import ElementPlus from 'element-plus'

import { ApiError } from '../../api/errors'

/**
 * JobsView「从公开职位源找职位（RemoteOK）」组件级单测（P2-5）。
 *
 * 覆盖：空关键词禁用搜索 → 输入后可搜；搜索成功渲染候选（粗排分/命中词/声明）；
 * 空结果与失败降级文案；导入为职位调用与成功/失败提示；导入后刷新列表。
 * 所有 API 与路由/认证 store 均替身化，不打网络。
 */

const mocks = vi.hoisted(() => ({
  push: vi.fn(),
  auth: {
    authenticated: true,
    loadCurrentUser: vi.fn()
  },
  jobsApi: {
    listJobs: vi.fn(),
    searchRemoteOkJobs: vi.fn(),
    importRemoteOkJob: vi.fn(),
    createJob: vi.fn(),
    extractJdFile: vi.fn(),
    getJob: vi.fn(),
    importJdFromUrl: vi.fn(),
    updateJob: vi.fn(),
    updateJobStatus: vi.fn()
  },
  ensureApplicationForJob: vi.fn()
}))

vi.mock('vue-router', () => ({
  useRoute: () => ({ fullPath: '/jobs', query: {}, hash: '' }),
  useRouter: () => ({ push: mocks.push })
}))
vi.mock('../../api/auth', () => ({
  getAccessToken: () => 'test-token',
  refreshSession: vi.fn().mockResolvedValue(true)
}))
vi.mock('../../stores/auth', () => ({ useAuthStore: () => mocks.auth }))
vi.mock('../../api/applications', () => ({
  ensureApplicationForJob: mocks.ensureApplicationForJob
}))
vi.mock('../../api/jobs', () => mocks.jobsApi)

import JobsView from '../JobsView.vue'

const SOURCE_NOTICE =
  '粗排仅按关键词命中（标题/标签/描述）计算，不是正式匹配分；导入为职位后请到「职位匹配」发起正式匹配。仅展示与导入，不自动投递。'

const CANDIDATES = [
  {
    candidateId: 'remoteok:100',
    sourceJobId: '100',
    title: 'Senior Java Backend Engineer',
    company: 'Acme',
    location: 'Remote',
    salaryText: 'USD 100000 - 120000',
    tags: ['java', 'backend', 'spring'],
    postedAt: '2026-12-10T00:00:00+00:00',
    sourceUrl: 'https://remoteok.com/remote-jobs/100',
    excerpt: 'Java and Spring Boot and MySQL',
    matchedKeywords: ['java'],
    roughScore: 7
  },
  {
    candidateId: 'remoteok:200',
    sourceJobId: '200',
    title: 'Python Data Engineer',
    company: 'Beta',
    location: 'US Only',
    salaryText: null,
    tags: ['python'],
    postedAt: '2026-12-01T00:00:00+00:00',
    sourceUrl: null,
    excerpt: 'Python SQL pipelines',
    matchedKeywords: ['python'],
    roughScore: 3
  }
]

function buttonByText(root: VueWrapper | DOMWrapper<Element>, label: string) {
  const button = root.findAll('button').find((item) => item.text().trim() === label)
  if (!button) {
    throw new Error(`未找到按钮：${label}`)
  }
  return button
}

async function mountJobs(): Promise<VueWrapper> {
  const wrapper = mount(JobsView, { global: { plugins: [ElementPlus] } })
  await flushPromises()
  return wrapper
}

describe('JobsView 公开职位源面板（组件）', () => {
  beforeEach(() => {
    vi.clearAllMocks()
    mocks.auth.authenticated = true
    mocks.auth.loadCurrentUser.mockResolvedValue(undefined)
    mocks.jobsApi.listJobs.mockResolvedValue({
      items: [],
      page: 1,
      pageSize: 20,
      total: 0,
      totalPages: 0
    })
  })

  it('渲染 RemoteOK 面板；空关键词时「搜索职位」禁用，输入后可点击', async () => {
    const wrapper = await mountJobs()

    const card = wrapper.find('.source-card')
    expect(card.exists()).toBe(true)
    expect(card.text()).toContain('从公开职位源找职位（RemoteOK）')
    expect(card.text()).toContain('不是正式匹配分')
    expect(card.text()).toContain('不会自动投递')

    const searchButton = buttonByText(card, '搜索职位')
    expect(searchButton.attributes('disabled')).toBeDefined()

    await card.find('input').setValue('java')
    await nextTick()
    expect(buttonByText(card, '搜索职位').attributes('disabled')).toBeUndefined()
  })

  it('搜索成功：调用 RemoteOK 搜索并渲染候选、粗排分、命中词与声明', async () => {
    mocks.jobsApi.searchRemoteOkJobs.mockResolvedValue({
      source: 'remoteok',
      keywords: ['java'],
      fetchedCount: 9,
      returnedCount: 2,
      candidates: CANDIDATES,
      notice: SOURCE_NOTICE
    })
    const wrapper = await mountJobs()
    const card = wrapper.find('.source-card')

    await card.find('input').setValue('java')
    await buttonByText(card, '搜索职位').trigger('click')
    await flushPromises()

    expect(mocks.jobsApi.searchRemoteOkJobs).toHaveBeenCalledWith('java', 20)
    const text = card.text()
    expect(text).toContain('拉取 9 条')
    expect(text).toContain('命中 2 条')
    expect(text).toContain('Senior Java Backend Engineer')
    expect(text).toContain('Acme')
    expect(text).toContain('粗排分 7')
    expect(text).toContain('命中：java')
    expect(text).toContain('Python Data Engineer')
    expect(text).toContain('不是正式匹配分')
    expect(card.findAll('button').filter((b) => b.text().trim() === '导入为职位')).toHaveLength(2)
  })

  it('搜索无命中：展示空态与可操作提示（不伪造候选）', async () => {
    mocks.jobsApi.searchRemoteOkJobs.mockResolvedValue({
      source: 'remoteok',
      keywords: ['spring'],
      fetchedCount: 0,
      returnedCount: 0,
      candidates: [],
      notice: `${SOURCE_NOTICE}未命中任何职位：RemoteOK 以英文标签/描述为主。`
    })
    const wrapper = await mountJobs()
    const card = wrapper.find('.source-card')

    await card.find('input').setValue('spring')
    await buttonByText(card, '搜索职位').trigger('click')
    await flushPromises()

    expect(card.text()).toContain('没有命中关键词的职位')
    expect(card.text()).toContain('未命中任何职位')
    expect(card.findAll('button').filter((b) => b.text().trim() === '导入为职位')).toHaveLength(0)
  })

  it('搜索失败（源不可用）：显示服务端错误文案，不渲染候选表', async () => {
    mocks.jobsApi.searchRemoteOkJobs.mockRejectedValue(
      new ApiError({
        kind: 'http',
        message: '职位源（RemoteOK）暂时不可用，请稍后重试',
        code: 50301,
        httpStatus: 503
      })
    )
    const wrapper = await mountJobs()
    const card = wrapper.find('.source-card')

    await card.find('input').setValue('java')
    await buttonByText(card, '搜索职位').trigger('click')
    await flushPromises()

    expect(card.text()).toContain('职位源（RemoteOK）暂时不可用，请稍后重试')
    expect(card.findAll('button').filter((b) => b.text().trim() === '导入为职位')).toHaveLength(0)
  })

  it('导入为职位：调用导入接口、显示结果提示并刷新职位列表', async () => {
    mocks.jobsApi.searchRemoteOkJobs.mockResolvedValue({
      source: 'remoteok',
      keywords: ['java'],
      fetchedCount: 9,
      returnedCount: 2,
      candidates: CANDIDATES,
      notice: SOURCE_NOTICE
    })
    mocks.jobsApi.importRemoteOkJob.mockResolvedValue({
      id: 15,
      title: 'Senior Java Backend Engineer',
      company: 'Acme'
    })
    const wrapper = await mountJobs()
    const card = wrapper.find('.source-card')

    await card.find('input').setValue('java')
    await buttonByText(card, '搜索职位').trigger('click')
    await flushPromises()
    const listCallsBeforeImport = mocks.jobsApi.listJobs.mock.calls.length

    await buttonByText(card, '导入为职位').trigger('click')
    await flushPromises()

    expect(mocks.jobsApi.importRemoteOkJob).toHaveBeenCalledWith('remoteok:100')
    expect(card.text()).toContain('已导入为职位 #15')
    expect(card.text()).toContain('Senior Java Backend Engineer')
    expect(mocks.jobsApi.listJobs.mock.calls.length).toBe(listCallsBeforeImport + 1)
  })

  it('导入失败（如重复 409）：显示服务端错误文案', async () => {
    mocks.jobsApi.searchRemoteOkJobs.mockResolvedValue({
      source: 'remoteok',
      keywords: ['java'],
      fetchedCount: 9,
      returnedCount: 2,
      candidates: CANDIDATES,
      notice: SOURCE_NOTICE
    })
    mocks.jobsApi.importRemoteOkJob.mockRejectedValue(
      new ApiError({
        kind: 'http',
        message: '该职位已存在',
        code: 40904,
        httpStatus: 409
      })
    )
    const wrapper = await mountJobs()
    const card = wrapper.find('.source-card')

    await card.find('input').setValue('java')
    await buttonByText(card, '搜索职位').trigger('click')
    await flushPromises()

    await buttonByText(card, '导入为职位').trigger('click')
    await flushPromises()

    expect(card.text()).toContain('该职位已存在')
  })
})
