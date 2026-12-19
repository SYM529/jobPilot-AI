import { beforeEach, describe, expect, it, vi } from 'vitest'
import { flushPromises, mount, type VueWrapper } from '@vue/test-utils'
import ElementPlus from 'element-plus'

import { ApiError } from '../../api/errors'

/**
 * LoginView 组件级单测（P2-5）。
 *
 * 覆盖：客户端校验（必填/邮箱格式/密码）不发请求；401/503 等错误分类文案；
 * 成功登录按 redirect 跳转；提交中禁用与按钮态；去注册跳转。
 * 依赖（router/auth store）全部替身化，不打网络。
 */

const mocks = vi.hoisted(() => ({
  push: vi.fn(),
  signIn: vi.fn(),
  routeQuery: {} as Record<string, unknown>
}))

vi.mock('vue-router', () => ({
  useRoute: () => ({ query: mocks.routeQuery }),
  useRouter: () => ({ push: mocks.push })
}))

vi.mock('../../stores/auth', () => ({
  useAuthStore: () => ({ signIn: mocks.signIn })
}))

import LoginView from '../LoginView.vue'

function mountLogin(): VueWrapper {
  return mount(LoginView, { global: { plugins: [ElementPlus] } })
}

function buttonByText(wrapper: VueWrapper, label: string) {
  const button = wrapper.findAll('button').find((item) => item.text().trim() === label)
  if (!button) {
    throw new Error(`未找到按钮：${label}`)
  }
  return button
}

async function fillAndSubmit(
  wrapper: VueWrapper,
  email: string,
  password: string
): Promise<void> {
  await wrapper.find('input[type="email"]').setValue(email)
  await wrapper.find('input[type="password"]').setValue(password)
  await wrapper.find('form').trigger('submit')
  await flushPromises()
}

describe('LoginView（组件）', () => {
  beforeEach(() => {
    mocks.push.mockReset()
    mocks.signIn.mockReset()
    mocks.routeQuery = {}
  })

  it('空表单提交：本地提示「请输入邮箱」，不调用登录接口也不跳转', async () => {
    const wrapper = mountLogin()

    await wrapper.find('form').trigger('submit')
    await flushPromises()

    expect(wrapper.text()).toContain('请输入邮箱')
    expect(mocks.signIn).not.toHaveBeenCalled()
    expect(mocks.push).not.toHaveBeenCalled()
  })

  it('邮箱格式不正确 / 缺密码：分别提示且不发请求', async () => {
    const badEmail = mountLogin()
    await fillAndSubmit(badEmail, 'not-an-email', 'secret-pass-123')
    expect(badEmail.text()).toContain('邮箱格式不正确')
    expect(mocks.signIn).not.toHaveBeenCalled()

    const noPassword = mountLogin()
    await fillAndSubmit(noPassword, 'user@example.com', '')
    expect(noPassword.text()).toContain('请输入密码')
    expect(mocks.signIn).not.toHaveBeenCalled()
  })

  it('401 凭据错误：展示后端文案与凭据提示，不跳转', async () => {
    mocks.signIn.mockRejectedValue(
      new ApiError({
        kind: 'http',
        message: '邮箱或密码错误',
        code: 40102,
        httpStatus: 401
      })
    )
    const wrapper = mountLogin()

    await fillAndSubmit(wrapper, 'user@example.com', 'wrong-password-123')

    expect(mocks.signIn).toHaveBeenCalledWith('user@example.com', 'wrong-password-123')
    expect(wrapper.text()).toContain('邮箱或密码错误')
    expect(wrapper.text()).toContain('请检查邮箱与密码后重试。')
    expect(mocks.push).not.toHaveBeenCalled()
    expect(wrapper.text()).toContain('登录')
    expect(wrapper.text()).not.toContain('登录中…')
  })

  it('503 服务不可用：提示服务不可用，不表述为密码错误', async () => {
    mocks.signIn.mockRejectedValue(
      new ApiError({
        kind: 'http',
        message: '服务暂时不可用，请稍后重试',
        code: 50301,
        httpStatus: 503
      })
    )
    const wrapper = mountLogin()

    await fillAndSubmit(wrapper, 'user@example.com', 'any-password-123')

    expect(wrapper.text()).toContain('认证服务暂时不可用，请稍后重试（这不是密码错误）')
    expect(wrapper.text()).toContain('认证服务当前暂不可用，与你的输入无关；请稍后重试。')
    expect(wrapper.text()).not.toContain('请检查邮箱与密码后重试。')
    expect(mocks.push).not.toHaveBeenCalled()
  })

  it('登录成功：按 redirect 跳转（不跳固定首页）', async () => {
    mocks.routeQuery = { redirect: '/jobs' }
    mocks.signIn.mockResolvedValue(undefined)
    const wrapper = mountLogin()

    await fillAndSubmit(wrapper, 'user@example.com', 'correct-password-123')

    expect(mocks.signIn).toHaveBeenCalledWith('user@example.com', 'correct-password-123')
    expect(mocks.push).toHaveBeenCalledWith('/jobs')
  })

  it('提交中：按钮显示「登录中…」且输入框禁用；完成后恢复', async () => {
    let release: (() => void) | undefined
    mocks.signIn.mockImplementation(
      () =>
        new Promise<void>((resolve) => {
          release = resolve
        })
    )
    const wrapper = mountLogin()

    await wrapper.find('input[type="email"]').setValue('user@example.com')
    await wrapper.find('input[type="password"]').setValue('correct-password-123')
    await wrapper.find('form').trigger('submit')
    await flushPromises()

    expect(wrapper.text()).toContain('登录中…')
    expect(wrapper.find('input[type="email"]').attributes('disabled')).toBeDefined()

    release?.()
    await flushPromises()

    expect(wrapper.text()).not.toContain('登录中…')
    expect(mocks.push).toHaveBeenCalledWith('/')
  })

  it('「没有账号？去注册」：带上当前 redirect 跳到注册页', async () => {
    mocks.routeQuery = { redirect: '/applications' }
    const wrapper = mountLogin()

    await buttonByText(wrapper, '没有账号？去注册').trigger('click')

    expect(mocks.push).toHaveBeenCalledWith({
      name: 'register',
      query: { redirect: '/applications' }
    })
  })
})
