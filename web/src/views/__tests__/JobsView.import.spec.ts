import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import { flushPromises, mount, type DOMWrapper, type VueWrapper } from '@vue/test-utils'
import { nextTick } from 'vue'
import ElementPlus from 'element-plus'

import { ApiError } from '../../api/errors'

/**
 * JobsView「JD 导入交互」组件级单测（P0-2 前端侧）。
 *
 * 覆盖：PDF/DOCX/TXT 文件提取 → 只填入编辑框（超长截断/错误文案）；
 * 公开网页链接抓取 → 只填入编辑框（trim/来源链接/超长截断/错误文案）；
 * 浏览器插件 `#import=` 预填（含 hashchange 监听与无效数据降级）；
 * 导入后必须由用户核对并显式保存职位，不自动创建。
 * 所有 API 与路由/认证 store 均替身化，不打网络。
 */

const JD = '岗位要求：Java 17、Spring Boot、MySQL，三年以上经验。'
const URL = 'https://example.com/jobs/42'

const mocks = vi.hoisted(() => ({
  push: vi.fn(),
  replace: vi.fn(),
  route: { fullPath: '/jobs', query: {}, hash: '' },
  auth: {
    authenticated: true,
    loadCurrentUser: vi.fn()
  },
  jobsApi: {
    listJobs: vi.fn(),
    createJob: vi.fn(),
    extractJdFile: vi.fn(),
    importJdFromUrl: vi.fn(),
    getJob: vi.fn(),
    searchRemoteOkJobs: vi.fn(),
    importRemoteOkJob: vi.fn(),
    updateJob: vi.fn(),
    updateJobStatus: vi.fn()
  },
  ensureApplicationForJob: vi.fn()
}))

vi.mock('vue-router', () => ({
  useRoute: () => mocks.route,
  useRouter: () => ({ push: mocks.push, replace: mocks.replace })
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

let mounted: VueWrapper | null = null

function buttonByText(root: VueWrapper | DOMWrapper<Element>, label: string) {
  const button = root.findAll('button').find((item) => item.text().trim() === label)
  if (!button) {
    throw new Error(`未找到按钮：${label}`)
  }
  return button
}

function createCard(wrapper: VueWrapper): DOMWrapper<Element> {
  const card = wrapper
    .findAll('.page-card')
    .find((item) => item.text().includes('新增职位（粘贴或上传 JD）'))
  if (!card) {
    throw new Error('未找到新增职位卡片')
  }
  return card
}

function formItemByLabel(root: VueWrapper | DOMWrapper<Element>, label: string): DOMWrapper<Element> {
  const item = root.findAll('.el-form-item').find((el) => {
    const labelEl = el.find('.el-form-item__label')
    return labelEl.exists() && labelEl.text().includes(label)
  })
  if (!item) {
    throw new Error(`未找到表单项：${label}`)
  }
  return item
}

async function mountCreate(): Promise<{ wrapper: VueWrapper; card: DOMWrapper<Element> }> {
  const wrapper = mount(JobsView, { global: { plugins: [ElementPlus] } })
  mounted = wrapper
  await flushPromises()
  await buttonByText(wrapper, '新增职位').trigger('click')
  await nextTick()
  return { wrapper, card: createCard(wrapper) }
}

function jdTextValue(wrapper: VueWrapper): string {
  return (wrapper.find('textarea').element as HTMLTextAreaElement).value
}

async function chooseFile(wrapper: VueWrapper, file: File): Promise<void> {
  const input = wrapper.find('input[type="file"]')
  Object.defineProperty(input.element, 'files', { value: [file], configurable: true })
  await input.trigger('change')
  await flushPromises()
}

describe('JobsView JD 导入交互（组件）', () => {
  beforeEach(() => {
    vi.clearAllMocks()
    mocks.route.hash = ''
    mocks.auth.authenticated = true
    mocks.auth.loadCurrentUser.mockResolvedValue(undefined)
    mocks.jobsApi.listJobs.mockResolvedValue({
      items: [],
      page: 1,
      pageSize: 20,
      total: 0,
      totalPages: 0
    })
    mocks.jobsApi.createJob.mockResolvedValue({ id: 42 })
    mocks.jobsApi.getJob.mockResolvedValue({
      id: 42,
      title: 'Backend Engineer',
      company: 'Acme',
      location: null,
      lifecycleStatus: 'active',
      createdAt: '2026-12-19T00:00:00+00:00',
      updatedAt: '2026-12-19T00:00:00+00:00',
      salaryText: null,
      jdText: JD,
      sourcePlatform: 'manual',
      sourceUrl: URL,
      firstSeen: '2026-12-19T00:00:00+00:00',
      lastSeen: '2026-12-19T00:00:00+00:00',
      provenance: []
    })
  })

  afterEach(() => {
    mounted?.unmount()
    mounted = null
  })

  it('文件导入成功：提取文本填入编辑框并提示核对，不自动创建职位', async () => {
    mocks.jobsApi.extractJdFile.mockResolvedValue({ text: JD, fileType: 'PDF' })
    const { wrapper, card } = await mountCreate()
    const file = new File(['jd'], 'jd.pdf', { type: 'application/pdf' })

    await chooseFile(wrapper, file)

    expect(mocks.jobsApi.extractJdFile).toHaveBeenCalledWith(file)
    expect(jdTextValue(wrapper)).toBe(JD)
    expect(card.text()).toContain('已从 jd.pdf 提取')
    expect(card.text()).toContain('（PDF），请核对后保存')
    expect(mocks.jobsApi.createJob).not.toHaveBeenCalled()
  })

  it('文件导入超长文本：截断到 200000 字符并给出警告', async () => {
    mocks.jobsApi.extractJdFile.mockResolvedValue({ text: 'x'.repeat(200001), fileType: 'TXT' })
    const { wrapper, card } = await mountCreate()

    await chooseFile(wrapper, new File(['jd'], 'jd.txt', { type: 'text/plain' }))

    expect(jdTextValue(wrapper)).toHaveLength(200000)
    expect(card.text()).toContain('提取文本超过 200000 字符，已截断')
    expect(mocks.jobsApi.createJob).not.toHaveBeenCalled()
  })

  it('文件解析失败：展示服务端错误文案，保留已有 JD', async () => {
    mocks.jobsApi.extractJdFile.mockRejectedValue(
      new ApiError({ kind: 'http', message: '不支持的文件类型', code: 40005, httpStatus: 400 })
    )
    const { wrapper, card } = await mountCreate()
    await formItemByLabel(card, '原始职位描述').find('textarea').setValue(JD)

    await chooseFile(wrapper, new File(['jd'], 'bad.exe', { type: 'application/octet-stream' }))

    expect(card.text()).toContain('不支持的文件类型')
    expect(jdTextValue(wrapper)).toBe(JD)
    expect(mocks.jobsApi.createJob).not.toHaveBeenCalled()
  })

  it('文件解析抛出非 ApiError：展示兜底文案', async () => {
    mocks.jobsApi.extractJdFile.mockRejectedValue(new Error('boom'))
    const { wrapper, card } = await mountCreate()

    await chooseFile(wrapper, new File(['jd'], 'jd.pdf', { type: 'application/pdf' }))

    expect(card.text()).toContain('JD 文件解析失败')
  })

  it('链接导入：空链接时抓取按钮禁用且不调用接口，输入后可点击', async () => {
    const { card } = await mountCreate()
    const button = buttonByText(card, '抓取')
    expect(button.attributes('disabled')).toBeDefined()

    await formItemByLabel(card, '网页链接').find('input').setValue('   ')
    await nextTick()
    expect(buttonByText(card, '抓取').attributes('disabled')).toBeDefined()

    await formItemByLabel(card, '网页链接').find('input').setValue(URL)
    await nextTick()
    expect(buttonByText(card, '抓取').attributes('disabled')).toBeUndefined()
    expect(mocks.jobsApi.importJdFromUrl).not.toHaveBeenCalled()
  })

  it('链接导入成功：trim 后抓取、填入 JD 与来源链接并提示核对', async () => {
    mocks.jobsApi.importJdFromUrl.mockResolvedValue({
      text: JD,
      sourceUrl: URL,
      truncated: false
    })
    const { card } = await mountCreate()

    await formItemByLabel(card, '网页链接').find('input').setValue(`  ${URL}  `)
    await buttonByText(card, '抓取').trigger('click')
    await flushPromises()

    expect(mocks.jobsApi.importJdFromUrl).toHaveBeenCalledWith(URL)
    expect(jdTextValue(mounted!)).toBe(JD)
    expect((formItemByLabel(card, '来源链接').find('input').element as HTMLInputElement).value).toBe(URL)
    expect(card.text()).toContain('已从链接提取')
    expect(card.text()).toContain('请核对后保存')
    expect(mocks.jobsApi.createJob).not.toHaveBeenCalled()
  })

  it('链接导入不覆盖用户已填写的来源链接', async () => {
    mocks.jobsApi.importJdFromUrl.mockResolvedValue({
      text: JD,
      sourceUrl: URL,
      truncated: false
    })
    const { card } = await mountCreate()
    const manualUrl = 'https://manual.example/job'
    await formItemByLabel(card, '来源链接').find('input').setValue(manualUrl)

    await formItemByLabel(card, '网页链接').find('input').setValue(URL)
    await buttonByText(card, '抓取').trigger('click')
    await flushPromises()

    expect((formItemByLabel(card, '来源链接').find('input').element as HTMLInputElement).value).toBe(manualUrl)
  })

  it('链接导入 truncated=true：截断文本并警告', async () => {
    mocks.jobsApi.importJdFromUrl.mockResolvedValue({
      text: 'y'.repeat(200001),
      sourceUrl: URL,
      truncated: true
    })
    const { card } = await mountCreate()

    await formItemByLabel(card, '网页链接').find('input').setValue(URL)
    await buttonByText(card, '抓取').trigger('click')
    await flushPromises()

    expect(jdTextValue(mounted!)).toHaveLength(200000)
    expect(card.text()).toContain('页面文本超过 200000 字符，已截断')
  })

  it('链接导入失败：展示服务端错误文案且不创建职位', async () => {
    mocks.jobsApi.importJdFromUrl.mockRejectedValue(
      new ApiError({ kind: 'http', message: '仅允许公开网页地址', code: 40006, httpStatus: 400 })
    )
    const { card } = await mountCreate()

    await formItemByLabel(card, '网页链接').find('input').setValue(URL)
    await buttonByText(card, '抓取').trigger('click')
    await flushPromises()

    expect(card.text()).toContain('仅允许公开网页地址')
    expect(mocks.jobsApi.createJob).not.toHaveBeenCalled()
    expect(buttonByText(card, '抓取').attributes('disabled')).toBeUndefined()
  })

  it('链接导入抛出非 ApiError：展示兜底文案', async () => {
    mocks.jobsApi.importJdFromUrl.mockRejectedValue(new Error('boom'))
    const { card } = await mountCreate()

    await formItemByLabel(card, '网页链接').find('input').setValue(URL)
    await buttonByText(card, '抓取').trigger('click')
    await flushPromises()

    expect(card.text()).toContain('JD 链接导入失败')
  })

  it('插件 #import= 预填表单并清除 hash（用户仍需核对保存）', async () => {
    mocks.route.hash = `#import=${encodeURIComponent(
      JSON.stringify({
        title: 'Plugin Job',
        company: 'Plugin Inc',
        jdText: JD,
        sourceUrl: URL,
        sourcePlatform: 'boss'
      })
    )}`
    const wrapper = mount(JobsView, { global: { plugins: [ElementPlus] } })
    mounted = wrapper
    await flushPromises()
    const card = createCard(wrapper)

    expect(card.text()).toContain('已从招聘网站导入，请核对后保存')
    expect((formItemByLabel(card, '职位名称').find('input').element as HTMLInputElement).value).toBe('Plugin Job')
    expect(jdTextValue(wrapper)).toBe(JD)
    expect((formItemByLabel(card, '来源链接').find('input').element as HTMLInputElement).value).toBe(URL)
    expect(mocks.replace).toHaveBeenCalledWith({ path: '/jobs' })
    expect(mocks.jobsApi.createJob).not.toHaveBeenCalled()
  })

  it('插件导入无效 JSON：提示手动填写，不伪造字段', async () => {
    mocks.route.hash = '#import=not-json'
    const wrapper = mount(JobsView, { global: { plugins: [ElementPlus] } })
    mounted = wrapper
    await flushPromises()
    const card = createCard(wrapper)

    expect(card.text()).toContain('导入数据无效，请手动填写')
    expect(jdTextValue(wrapper)).toBe('')
    expect(mocks.jobsApi.createJob).not.toHaveBeenCalled()
  })

  it('插件在已打开页面改变 hash：hashchange 事件触发预填', async () => {
    const { wrapper } = await mountCreate()
    mocks.route.hash = `#import=${encodeURIComponent(
      JSON.stringify({ title: 'Hash Job', company: 'Hash Inc', jdText: JD })
    )}`

    window.dispatchEvent(new Event('hashchange'))
    await flushPromises()

    const card = createCard(wrapper)
    expect((formItemByLabel(card, '职位名称').find('input').element as HTMLInputElement).value).toBe('Hash Job')
    expect(jdTextValue(wrapper)).toBe(JD)
    expect((formItemByLabel(card, '来源平台').find('input').element as HTMLInputElement).value).toBe('manual')
  })

  it('导入后由用户核对并显式保存：createJob 携带导入文本与来源链接', async () => {
    mocks.jobsApi.importJdFromUrl.mockResolvedValue({ text: JD, sourceUrl: URL, truncated: false })
    const { wrapper, card } = await mountCreate()
    await formItemByLabel(card, '职位名称').find('input').setValue('Backend Engineer')
    await formItemByLabel(card, '公司名称').find('input').setValue('Acme')
    await formItemByLabel(card, '网页链接').find('input').setValue(URL)
    await buttonByText(card, '抓取').trigger('click')
    await flushPromises()

    await buttonByText(card, '保存职位').trigger('click')
    await flushPromises()

    expect(mocks.jobsApi.createJob).toHaveBeenCalledTimes(1)
    expect(mocks.jobsApi.createJob).toHaveBeenCalledWith({
      title: 'Backend Engineer',
      company: 'Acme',
      location: null,
      salaryText: null,
      jdText: JD,
      sourcePlatform: null,
      sourceUrl: URL
    })
    expect(mocks.jobsApi.getJob).toHaveBeenCalledWith(42)
  })

  it('清空按钮重置导入文本、链接与提示', async () => {
    mocks.jobsApi.extractJdFile.mockResolvedValue({ text: JD, fileType: 'PDF' })
    const { wrapper, card } = await mountCreate()
    await chooseFile(wrapper, new File(['jd'], 'jd.pdf', { type: 'application/pdf' }))
    await formItemByLabel(card, '网页链接').find('input').setValue(URL)
    expect(card.text()).toContain('已从 jd.pdf 提取')

    await buttonByText(card, '清空').trigger('click')
    await nextTick()

    expect(jdTextValue(wrapper)).toBe('')
    expect((formItemByLabel(card, '网页链接').find('input').element as HTMLInputElement).value).toBe('')
    expect(card.text()).not.toContain('已从 jd.pdf 提取')
  })
})
