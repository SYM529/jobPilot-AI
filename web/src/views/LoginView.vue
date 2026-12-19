<script setup lang="ts">
import { reactive, ref } from 'vue'
import { useRoute, useRouter } from 'vue-router'

import { ApiError } from '../api/errors'
import { useAuthStore } from '../stores/auth'

/**
 * 登录页（E.2-C3）。
 *
 * 边界约定：
 * - 一切以真实响应为准：**任何失败都不会进入应用**（不伪造登录成功）；
 * - 401 / 403 / 409 / 422 / 503 给出<b>不同</b>提示，尤其 503 是"服务不可用"，
 *   不得被表述为"密码错误"；
 * - 409（并发刷新冲突）即使出现也只展示后端消息，不清空任何状态、不强制登出；
 * - 密码只在内存中传给登录请求，不落任何本地存储；登录态由 HttpOnly refresh cookie
 *   与内存 access token 维护（见 api/auth.ts）。
 */

const route = useRoute()
const router = useRouter()
const auth = useAuthStore()

const form = reactive({ email: '', password: '' })
const submitting = ref(false)
const errorMessage = ref<string | null>(null)
const errorKind = ref<'credentials' | 'untrusted' | 'disabled' | 'unavailable' | 'conflict' | 'other' | null>(null)

/** 基础校验：必填 + 邮箱形态。与后端语义对齐——格式问题在客户端提示，不发送请求。 */
function validate(): string | null {
  const email = form.email.trim()
  if (!email) {
    return '请输入邮箱'
  }
  if (!/^[^\s@]+@[^\s@]+\.[^\s@]+$/.test(email)) {
    return '邮箱格式不正确'
  }
  if (!form.password) {
    return '请输入密码'
  }
  return null
}

/** 按 API 契约把失败分类为不同提示。 */
function classifyFailure(error: unknown): void {
  if (!(error instanceof ApiError)) {
    errorKind.value = 'other'
    errorMessage.value = error instanceof Error ? error.message : '未知错误'
    return
  }
  if (error.httpStatus === 503) {
    errorKind.value = 'unavailable'
    errorMessage.value = '认证服务暂时不可用，请稍后重试（这不是密码错误）'
    return
  }
  if (error.httpStatus === 403 || error.code === 40301) {
    errorKind.value = 'untrusted'
    errorMessage.value = '请求来源不可信，请刷新页面后重试'
    return
  }
  if (error.httpStatus === 422 || error.code === 42202) {
    errorKind.value = 'disabled'
    errorMessage.value = '账号已停用，请联系管理员'
    return
  }
  if (error.httpStatus === 409) {
    // 契约：409 是并发/冲突，重试类语义——不清状态、不登出
    errorKind.value = 'conflict'
    errorMessage.value = error.message || '请求冲突，请稍后重试'
    return
  }
  // 401（40101/40102）：后端统一文案「邮箱或密码错误」，前端不自行区分
  errorKind.value = 'credentials'
  errorMessage.value = error.message || '邮箱或密码错误'
}

function goRegister(): void {
  const redirect = typeof route.query.redirect === 'string' ? route.query.redirect : undefined
  void router.push({ name: 'register', query: redirect ? { redirect } : {} })
}

async function onSubmit(): Promise<void> {
  const problem = validate()
  if (problem) {
    errorKind.value = 'other'
    errorMessage.value = problem
    return
  }
  submitting.value = true
  errorMessage.value = null
  try {
    await auth.signIn(form.email, form.password)
    // 登录成功（后端真实 201）才跳转；redirect 保持登录前想去的页面
    const redirect = typeof route.query.redirect === 'string' ? route.query.redirect : '/'
    await router.push(redirect)
  } catch (error) {
    classifyFailure(error)
  } finally {
    submitting.value = false
  }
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
        <h1>让每一次求职，<br />都有证据。</h1>
        <p>从简历解析、事实确认到匹配报告与材料审批，全流程可追溯。</p>
        <ul class="auth-points">
          <li>简历与职位只属于你，不接入任何招聘平台</li>
          <li>只有你确认过的事实，才会参与匹配与材料生成</li>
          <li>不自动投递，关键动作始终由你决定</li>
        </ul>
      </div>

      <p class="auth-brand-foot">人工操作 · 不自动投递 · 凭据不落本地存储</p>
    </aside>

    <div class="auth-form-wrap">
      <el-card shadow="never" class="auth-card">
        <template #header>
          <div class="auth-card-head">
            <span>登录 JobPilot AI</span>
            <span class="auth-card-sub">
              登录需要后端认证服务就绪；服务暂不可用时会单独提示，不计为密码错误。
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
          <el-form-item label="密码">
            <el-input
              v-model="form.password"
              type="password"
              size="large"
              autocomplete="current-password"
              show-password
              placeholder="登录密码"
              :disabled="submitting"
            />
          </el-form-item>

          <el-button
            type="primary"
            class="submit"
            :loading="submitting"
            native-type="submit"
          >
            {{ submitting ? '登录中…' : '登录' }}
          </el-button>
        </el-form>

        <el-alert
          v-if="errorMessage"
          class="auth-result"
          :type="errorKind === 'unavailable' ? 'warning' : 'error'"
          :closable="false"
          show-icon
          :title="errorMessage"
        >
          <template #default>
            <p v-if="errorKind === 'credentials'" class="auth-error-line">请检查邮箱与密码后重试。</p>
            <p v-else-if="errorKind === 'disabled'" class="auth-error-line">该账号无法登录；如有疑问请联系管理员。</p>
            <p v-else-if="errorKind === 'unavailable'" class="auth-error-line">
              认证服务当前暂不可用，与你的输入无关；请稍后重试。
            </p>
          </template>
        </el-alert>

        <div class="auth-footer">
          <el-button link type="primary" @click="goRegister">没有账号？去注册</el-button>
        </div>

        <p class="auth-hint">
          登录状态由 HttpOnly Cookie 与内存令牌维护；本站不会把凭据写入任何本地存储。
        </p>
      </el-card>
    </div>
  </section>
</template>
