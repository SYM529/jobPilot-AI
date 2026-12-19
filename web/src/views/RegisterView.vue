<script setup lang="ts">
import { reactive, ref } from 'vue'
import { useRoute, useRouter } from 'vue-router'

import { ApiError } from '../api/errors'
import { register } from '../api/auth'

/**
 * 注册页（E.2-C4，契约 A-1 已批准）。
 *
 * 边界约定：
 * - 一切以真实响应为准：**任何失败都不会产生已登录状态**（注册不返回令牌）；
 * - 注册成功（后端真实 201）后<b>不自动登录</b>——按契约跳转登录页，让用户用新凭据登录；
 * - 409（40902 邮箱已存在）、400（40001 字段校验，含 data.errors 明细）、503 各自独立提示；
 * - 密码只在内存中传给注册请求，不落任何本地存储。
 */

const route = useRoute()
const router = useRouter()

const form = reactive({ email: '', password: '', displayName: '' })
const submitting = ref(false)
const successMessage = ref<string | null>(null)
const errorMessage = ref<string | null>(null)
const errorDetails = ref<string[]>([])
const errorKind = ref<'duplicate' | 'validation' | 'unavailable' | 'other' | null>(null)

/** 基础校验：与后端规则对齐（email 形态 / password 12~128 / displayName 非空 ≤64）。 */
function validate(): string | null {
  const email = form.email.trim()
  if (!email) {
    return '请输入邮箱'
  }
  if (!/^[^\s@]+@[^\s@]+\.[^\s@]+$/.test(email)) {
    return '邮箱格式不正确'
  }
  if (form.password.length < 12 || form.password.length > 128) {
    return '密码长度必须在 12~128 字符之间'
  }
  if (!form.displayName.trim()) {
    return '请输入展示名'
  }
  if (form.displayName.trim().length > 64) {
    return '展示名长度不得超过 64'
  }
  return null
}

function classifyFailure(error: unknown): void {
  if (!(error instanceof ApiError)) {
    errorKind.value = 'other'
    errorDetails.value = []
    errorMessage.value = error instanceof Error ? error.message : '未知错误'
    return
  }
  if (error.httpStatus === 503) {
    errorKind.value = 'unavailable'
    errorDetails.value = []
    errorMessage.value = '服务暂时不可用，请稍后重试'
    return
  }
  if (error.code === 40902) {
    errorKind.value = 'duplicate'
    errorDetails.value = []
    errorMessage.value = error.message || '该邮箱已被注册'
    return
  }
  if (error.code === 40001 && error.details && error.details.length > 0) {
    errorKind.value = 'validation'
    errorMessage.value = error.message || '请求参数校验失败'
    errorDetails.value = error.details.map((item) => `${item.field}：${item.reason}`)
    return
  }
  errorKind.value = 'other'
  errorDetails.value = []
  errorMessage.value = error.message || '注册失败，请稍后重试'
}

async function onSubmit(): Promise<void> {
  const problem = validate()
  if (problem) {
    errorKind.value = 'validation'
    errorDetails.value = []
    errorMessage.value = problem
    return
  }
  submitting.value = true
  errorMessage.value = null
  successMessage.value = null
  try {
    await register(form.email, form.password, form.displayName)
    // 真实 201 才进入成功态；契约 A-1：不自动登录 → 引导去登录页
    successMessage.value = '注册成功，请使用新账号登录'
    const redirect = typeof route.query.redirect === 'string' ? route.query.redirect : undefined
    await router.push({ name: 'login', query: redirect ? { redirect, registered: '1' } : {} })
  } catch (error) {
    classifyFailure(error)
  } finally {
    submitting.value = false
  }
}

function goLogin(): void {
  const redirect = typeof route.query.redirect === 'string' ? route.query.redirect : undefined
  void router.push({ name: 'login', query: redirect ? { redirect } : {} })
}
</script>

<template>
  <section class="auth-page">
    <aside class="auth-brand">
      <div class="auth-brand-top">
        <span class="auth-brand-mark">J</span>
        <span>JobPilot AI</span>
      </div>

      <div class="auth-brand-copy">
        <h1>从一份简历，<br />建立你的求职证据链。</h1>
        <p>账号只服务于你自己的求职流程，数据隔离、可追溯、可随时退出。</p>
        <ul class="auth-points">
          <li>每个账号的数据相互隔离，越权访问统一拒绝</li>
          <li>事实、匹配与材料都保留来源与版本</li>
          <li>注册不会自动登录，也不会自动投递</li>
        </ul>
      </div>

      <p class="auth-brand-foot">人工操作 · 不自动投递 · 凭据不落本地存储</p>
    </aside>

    <div class="auth-form-wrap">
      <el-card shadow="never" class="auth-card auth-card--wide">
        <template #header>
          <div class="auth-card-head">
            <span>注册 JobPilot AI 账号</span>
            <span class="auth-card-sub">
              注册需要后端数据库服务就绪；服务暂不可用时会单独提示，请稍后重试。
            </span>
          </div>
        </template>

        <el-form label-position="top" @submit.prevent="onSubmit">
          <el-form-item label="邮箱">
            <el-input
              v-model="form.email"
              type="email"
              size="large"
              autocomplete="username"
              placeholder="user@example.com"
              :disabled="submitting"
            />
          </el-form-item>
          <el-form-item label="密码（12~128 字符）">
            <el-input
              v-model="form.password"
              type="password"
              size="large"
              autocomplete="new-password"
              show-password
              placeholder="至少 12 个字符"
              :disabled="submitting"
            />
          </el-form-item>
          <el-form-item label="展示名（≤64）">
            <el-input
              v-model="form.displayName"
              size="large"
              maxlength="64"
              show-word-limit
              placeholder="例如：张三"
              :disabled="submitting"
            />
          </el-form-item>

          <el-button
            type="primary"
            class="submit"
            :loading="submitting"
            native-type="submit"
          >
            {{ submitting ? '注册中…' : '注册' }}
          </el-button>
        </el-form>

        <el-alert
          v-if="successMessage"
          class="auth-result"
          type="success"
          :closable="false"
          show-icon
          :title="successMessage"
          description="注册不会自动登录；请使用刚注册的邮箱与密码登录。"
        />

        <el-alert
          v-if="errorMessage"
          class="auth-result"
          :type="errorKind === 'unavailable' ? 'warning' : 'error'"
          :closable="false"
          show-icon
          :title="errorMessage"
        >
          <template #default>
            <ul v-if="errorDetails.length > 0" class="auth-error-line">
              <li v-for="item in errorDetails" :key="item">{{ item }}</li>
            </ul>
            <p v-else-if="errorKind === 'duplicate'" class="auth-error-line">
              请换一个邮箱，或直接用该邮箱登录。
            </p>
            <p v-else-if="errorKind === 'unavailable'" class="auth-error-line">
              注册服务当前暂不可用，与你的输入无关；请稍后重试。
            </p>
          </template>
        </el-alert>

        <div class="auth-footer">
          <el-button link type="primary" @click="goLogin">已有账号？去登录</el-button>
        </div>
      </el-card>
    </div>
  </section>
</template>
