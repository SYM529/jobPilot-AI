import { beforeEach, describe, expect, it, vi } from 'vitest'
import { flushPromises, mount, type VueWrapper } from '@vue/test-utils'
import { nextTick } from 'vue'
import ElementPlus, { ElMessage, ElMessageBox } from 'element-plus'

import { ApiError } from '../../api/errors'
import type { AiCredentialView } from '../../api/aiCredential'

/**
 * SettingsView 组件级单测（P2-5 扩展 / BYOK 前端入口）。
 *
 * 覆盖：运行配置只读展示；未配置态；已配置态（回填、尾号、时间、删除按钮）；
 * 无效密钥状态；功能未启用（50101/50103）与加载失败；本地校验（Base URL/模型名/
 * 首次必须填 Key）；保存成功（trim + 密钥不回显 + 表单回填 + 清空 key）；已配置留空
 * Key 沿用；保存/测试连接/删除失败提示；连接测试 ok=true / ok=false / 异常；
 * 删除二次确认（取消不请求 / 确认成功回到未配置）；服务商预设填充 Base URL。
 * aiCredential API 与 http 常量替身化，不打网络。
 */

const mocks = vi.hoisted(() => ({
  getAiCredential: vi.fn(),
  saveAiCredential: vi.fn(),
  deleteAiCredential: vi.fn(),
  testAiCredential: vi.fn()
}))

vi.mock('../../api/aiCredential', async (importOriginal) => {
  const actual = await importOriginal<typeof import('../../api/aiCredential')>()
  return {
    ...actual,
    getAiCredential: mocks.getAiCredential,
    saveAiCredential: mocks.saveAiCredential,
    deleteAiCredential: mocks.deleteAiCredential,
    testAiCredential: mocks.testAiCredential
  }
})
vi.mock('../../api/http', () => ({
  API_BASE_URL: 'http://127.0.0.1:8081/api/v1',
  DEFAULT_TIMEOUT_MS: 15000
}))

import SettingsView from '../SettingsView.vue'

const UNCONFIGURED: AiCredentialView = {
  configured: false,
  provider: null,
  baseUrl: null,
  model: null,
  keyHint: null,
  status: null,
  lastVerifiedAt: null,
  updatedAt: null
}

const SAVED: AiCredentialView = {
  configured: true,
  provider: 'openai_compatible',
  baseUrl: 'https://api.deepseek.com/v1',
  model: 'deepseek-chat',
  keyHint: '…1234',
  status: 'active',
  lastVerifiedAt: '2026-12-15T10:00:00Z',
  updatedAt: '2026-12-16T10:00:00Z'
}

function buttonByText(wrapper: VueWrapper, label: string) {
  const button = wrapper.findAll('button').find((item) => item.text().trim() === label)
  if (!button) {
    throw new Error(`未找到按钮：${label}`)
  }
  return button
}

async function mountSettings(): Promise<VueWrapper> {
  const wrapper = mount(SettingsView, { global: { plugins: [ElementPlus] } })
  await flushPromises()
  return wrapper
}

function baseUrlInput(wrapper: VueWrapper) {
  return wrapper.find('input[placeholder="https://api.deepseek.com/v1"]')
}
function modelInput(wrapper: VueWrapper) {
  return wrapper.find('input[placeholder="deepseek-chat"]')
}
function apiKeyInput(wrapper: VueWrapper) {
  return wrapper.find('input[placeholder="sk-..."]')
}

async function fillForm(
  wrapper: VueWrapper,
  values: { baseUrl?: string; model?: string; apiKey?: string }
): Promise<void> {
  if (values.baseUrl !== undefined) {
    await baseUrlInput(wrapper).setValue(values.baseUrl)
  }
  if (values.model !== undefined) {
    await modelInput(wrapper).setValue(values.model)
  }
  if (values.apiKey !== undefined) {
    await apiKeyInput(wrapper).setValue(values.apiKey)
  }
}

describe('SettingsView（组件）', () => {
  beforeEach(() => {
    vi.clearAllMocks()
    mocks.getAiCredential.mockResolvedValue(UNCONFIGURED)
    mocks.saveAiCredential.mockResolvedValue(SAVED)
    mocks.deleteAiCredential.mockResolvedValue(UNCONFIGURED)
    mocks.testAiCredential.mockResolvedValue({
      ok: true,
      latencyMs: 12,
      model: 'deepseek-chat',
      message: 'ok'
    })
    vi.spyOn(ElMessageBox, 'confirm').mockRejectedValue('cancel' as never)
  })

  it('未配置：展示运行配置与 BYOK 说明、空态与表单，无删除按钮', async () => {
    const wrapper = await mountSettings()
    const text = wrapper.text()

    expect(mocks.getAiCredential).toHaveBeenCalled()
    expect(text).toContain('查看运行配置，并管理你自己的 AI 模型密钥。')
    expect(text).toContain('API 基础路径')
    expect(text).toContain('http://127.0.0.1:8081/api/v1')
    expect(text).toContain('请求超时')
    expect(text).toContain('15000 ms')
    expect(text).toContain('JWT access token（内存中）+ HttpOnly refresh cookie')
    expect(text).toContain('用户自带 API Key（BYOK）；未配置时不调用外部模型')

    expect(text).toContain('AI 模型密钥（自带 Key）')
    expect(text).toContain('你的 Key，你的账单')
    expect(text).toContain('密钥仅用于你本人发起的请求，加密保存在服务器且不回显')

    // 未配置时 Key 标签不带「留空沿用」，且无删除按钮
    expect(text).toContain('API Key')
    expect(text).not.toContain('留空则沿用已保存密钥')
    expect(wrapper.findAll('button').some((b) => b.text().trim() === '删除')).toBe(false)
    expect(buttonByText(wrapper, '保存').exists()).toBe(true)
    expect(buttonByText(wrapper, '测试连接').exists()).toBe(true)

    expect(text).toContain('尚未配置个人模型密钥')
    expect(text).toContain('语义核验等需要模型的能力将不可用')
  })

  it('已配置：回填地址/模型、展示尾号与时间、显示删除按钮，Key 输入框为空', async () => {
    mocks.getAiCredential.mockResolvedValue(SAVED)
    const wrapper = await mountSettings()
    const text = wrapper.text()

    expect((baseUrlInput(wrapper).element as HTMLInputElement).value).toBe(
      'https://api.deepseek.com/v1'
    )
    expect((modelInput(wrapper).element as HTMLInputElement).value).toBe('deepseek-chat')
    expect((apiKeyInput(wrapper).element as HTMLInputElement).value).toBe('')

    expect(text).toContain('API Key（留空则沿用已保存密钥）')
    expect(text).toContain('已配置')
    expect(text).toContain('deepseek-chat')
    expect(text).toContain('…1234')
    expect(text).toContain(new Date('2026-12-15T10:00:00Z').toLocaleString())
    expect(text).toContain(new Date('2026-12-16T10:00:00Z').toLocaleString())
    expect(text).not.toContain('尚未配置个人模型密钥')
    expect(wrapper.findAll('button').some((b) => b.text().trim() === '删除')).toBe(true)
  })

  it('已配置但密钥无效：状态标签显示「密钥无效」', async () => {
    mocks.getAiCredential.mockResolvedValue({ ...SAVED, status: 'invalid' })
    const wrapper = await mountSettings()

    expect(wrapper.text()).toContain('密钥无效')
    expect(wrapper.text()).not.toContain('已配置')
  })

  it.each([50101, 50103])('功能未启用（code=%i）：展示未启用提示，不渲染表单', async (code) => {
    mocks.getAiCredential.mockRejectedValue(
      new ApiError({ kind: 'http', message: 'feature off', code, httpStatus: 501 })
    )
    const wrapper = await mountSettings()
    const text = wrapper.text()

    expect(text).toContain('个人模型密钥功能未启用')
    expect(text).toContain('当前部署未开启 BYOK')
    expect(wrapper.findAll('button').some((b) => b.text().trim() === '保存')).toBe(false)
    expect(text).not.toContain('尚未配置个人模型密钥')
  })

  it('凭据加载失败（非功能开关错误）：展示服务端错误文案，不渲染表单', async () => {
    mocks.getAiCredential.mockRejectedValue(
      new ApiError({ kind: 'http', message: '凭据服务暂时不可用', code: 50010, httpStatus: 500 })
    )
    const wrapper = await mountSettings()
    const text = wrapper.text()

    expect(text).toContain('凭据服务暂时不可用')
    expect(wrapper.findAll('button').some((b) => b.text().trim() === '保存')).toBe(false)
    expect(text).not.toContain('个人模型密钥功能未启用')
  })

  it('本地校验：地址/模型名缺失与首次未填 Key 均拦截，不发请求', async () => {
    const warn = vi.spyOn(ElMessage, 'warning')
    const wrapper = await mountSettings()

    await buttonByText(wrapper, '测试连接').trigger('click')
    expect(warn).toHaveBeenLastCalledWith('请填写模型服务地址（Base URL）')
    expect(mocks.testAiCredential).not.toHaveBeenCalled()

    await fillForm(wrapper, { baseUrl: 'https://api.deepseek.com/v1' })
    await buttonByText(wrapper, '保存').trigger('click')
    expect(warn).toHaveBeenLastCalledWith('请填写模型名')
    expect(mocks.saveAiCredential).not.toHaveBeenCalled()

    await fillForm(wrapper, { model: 'deepseek-chat' })
    await buttonByText(wrapper, '测试连接').trigger('click')
    await buttonByText(wrapper, '保存').trigger('click')
    expect(warn).toHaveBeenLastCalledWith('首次配置必须填写 API Key')
    expect(mocks.testAiCredential).not.toHaveBeenCalled()
    expect(mocks.saveAiCredential).not.toHaveBeenCalled()
  })

  it('保存成功：trim 后提交、成功提示、回填状态与清空 Key 输入，明文密钥不回显', async () => {
    const success = vi.spyOn(ElMessage, 'success')
    const wrapper = await mountSettings()

    await fillForm(wrapper, {
      baseUrl: '  https://api.deepseek.com/v1  ',
      model: ' deepseek-chat ',
      apiKey: 'sk-secret-1234'
    })
    await buttonByText(wrapper, '保存').trigger('click')
    await flushPromises()

    expect(mocks.saveAiCredential).toHaveBeenCalledWith({
      provider: 'openai_compatible',
      baseUrl: 'https://api.deepseek.com/v1',
      model: 'deepseek-chat',
      apiKey: 'sk-secret-1234'
    })
    expect(success).toHaveBeenCalledWith('已保存；密钥仅加密存储，不会回显')
    // Key 输入已清空；状态区显示脱敏尾号，页面不出现明文
    expect((apiKeyInput(wrapper).element as HTMLInputElement).value).toBe('')
    expect(wrapper.text()).toContain('已配置')
    expect(wrapper.text()).toContain('…1234')
    expect(wrapper.text()).not.toContain('sk-secret-1234')
    expect(wrapper.text()).not.toContain('尚未配置个人模型密钥')
    expect(wrapper.findAll('button').some((b) => b.text().trim() === '删除')).toBe(true)
  })

  it('已配置后留空 Key 保存：允许沿用已存密钥（apiKey 为空字符串仍满足校验）', async () => {
    mocks.getAiCredential.mockResolvedValue(SAVED)
    mocks.saveAiCredential.mockResolvedValue({
      ...SAVED,
      model: 'deepseek-reasoner',
      updatedAt: '2026-12-19T10:00:00Z'
    })
    const wrapper = await mountSettings()

    await fillForm(wrapper, { model: 'deepseek-reasoner' })
    await buttonByText(wrapper, '保存').trigger('click')
    await flushPromises()

    expect(mocks.saveAiCredential).toHaveBeenCalledWith({
      provider: 'openai_compatible',
      baseUrl: 'https://api.deepseek.com/v1',
      model: 'deepseek-reasoner',
      apiKey: ''
    })
    expect(wrapper.text()).toContain('deepseek-reasoner')
  })

  it('保存失败：展示错误提示，状态保持未配置', async () => {
    const error = vi.spyOn(ElMessage, 'error')
    const success = vi.spyOn(ElMessage, 'success')
    mocks.saveAiCredential.mockRejectedValue(
      new ApiError({ kind: 'http', message: '密钥校验失败，请检查后重试', code: 42215, httpStatus: 422 })
    )
    const wrapper = await mountSettings()

    await fillForm(wrapper, {
      baseUrl: 'https://api.deepseek.com/v1',
      model: 'deepseek-chat',
      apiKey: 'sk-bad'
    })
    await buttonByText(wrapper, '保存').trigger('click')
    await flushPromises()

    expect(error).toHaveBeenCalledWith('密钥校验失败，请检查后重试')
    expect(success).not.toHaveBeenCalledWith('已保存；密钥仅加密存储，不会回显')
    expect(wrapper.text()).toContain('尚未配置个人模型密钥')
    expect(wrapper.findAll('button').some((b) => b.text().trim() === '删除')).toBe(false)
  })

  it('测试连接：ok=true 显示延迟与模型；ok=false 与异常均显示错误文案', async () => {
    const success = vi.spyOn(ElMessage, 'success')
    const error = vi.spyOn(ElMessage, 'error')
    const wrapper = await mountSettings()
    await fillForm(wrapper, {
      baseUrl: 'https://api.deepseek.com/v1',
      model: 'deepseek-chat',
      apiKey: 'sk-secret-1234'
    })

    await buttonByText(wrapper, '测试连接').trigger('click')
    await flushPromises()
    expect(mocks.testAiCredential).toHaveBeenLastCalledWith({
      provider: 'openai_compatible',
      baseUrl: 'https://api.deepseek.com/v1',
      model: 'deepseek-chat',
      apiKey: 'sk-secret-1234'
    })
    expect(success).toHaveBeenCalledWith('连接正常（12ms，模型 deepseek-chat）')

    mocks.testAiCredential.mockResolvedValueOnce({
      ok: false,
      latencyMs: 0,
      model: 'deepseek-chat',
      message: '模型密钥无效或没有访问权限'
    })
    await buttonByText(wrapper, '测试连接').trigger('click')
    await flushPromises()
    expect(error).toHaveBeenLastCalledWith('模型密钥无效或没有访问权限')

    mocks.testAiCredential.mockRejectedValueOnce(
      new ApiError({ kind: 'timeout', message: '模型连接测试超时', code: null, httpStatus: null })
    )
    await buttonByText(wrapper, '测试连接').trigger('click')
    await flushPromises()
    expect(error).toHaveBeenLastCalledWith('模型连接测试超时')
  })

  it('删除：二次确认取消不请求；确认后删除成功并回到未配置态', async () => {
    mocks.getAiCredential.mockResolvedValue(SAVED)
    const success = vi.spyOn(ElMessage, 'success')
    const wrapper = await mountSettings()
    const confirm = vi.spyOn(ElMessageBox, 'confirm')

    // 取消：不调用删除接口，仍为已配置
    await buttonByText(wrapper, '删除').trigger('click')
    await flushPromises()
    expect(confirm).toHaveBeenCalled()
    expect(mocks.deleteAiCredential).not.toHaveBeenCalled()
    expect(wrapper.text()).toContain('已配置')

    // 确认：调用删除接口，成功提示并回到未配置态
    confirm.mockResolvedValue('confirm' as never)
    await buttonByText(wrapper, '删除').trigger('click')
    await flushPromises()
    expect(mocks.deleteAiCredential).toHaveBeenCalledTimes(1)
    expect(success).toHaveBeenCalledWith('已删除')
    expect(wrapper.text()).toContain('尚未配置个人模型密钥')
    expect(wrapper.text()).not.toContain('已配置')
    expect(wrapper.findAll('button').some((b) => b.text().trim() === '删除')).toBe(false)
    expect((apiKeyInput(wrapper).element as HTMLInputElement).value).toBe('')
  })

  it('删除失败：展示错误文案并保持已配置状态', async () => {
    mocks.getAiCredential.mockResolvedValue(SAVED)
    mocks.deleteAiCredential.mockRejectedValue(
      new ApiError({ kind: 'http', message: '删除失败，请稍后重试', code: 50011, httpStatus: 500 })
    )
    const error = vi.spyOn(ElMessage, 'error')
    const wrapper = await mountSettings()
    vi.spyOn(ElMessageBox, 'confirm').mockResolvedValue('confirm' as never)

    await buttonByText(wrapper, '删除').trigger('click')
    await flushPromises()

    expect(error).toHaveBeenCalledWith('删除失败，请稍后重试')
    expect(wrapper.text()).toContain('已配置')
    expect(wrapper.findAll('button').some((b) => b.text().trim() === '删除')).toBe(true)
  })

  it('服务商预设：选择预设后填充对应 Base URL', async () => {
    const wrapper = await mountSettings()

    const select = wrapper.findComponent({ name: 'ElSelect' })
    expect(select.exists()).toBe(true)
    select.vm.$emit('change', 'DeepSeek')
    await nextTick()

    expect((baseUrlInput(wrapper).element as HTMLInputElement).value).toBe(
      'https://api.deepseek.com/v1'
    )
  })
})
