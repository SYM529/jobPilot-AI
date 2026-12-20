<script setup lang="ts">
import { computed, onMounted, reactive, ref } from 'vue'
import { ElMessage, ElMessageBox } from 'element-plus'

import { ApiError } from '../api/errors'
import {
  PROVIDER_PRESETS,
  deleteAiCredential,
  getAiCredential,
  saveAiCredential,
  testAiCredential,
  type AiCredentialRequest,
  type AiCredentialView
} from '../api/aiCredential'
import { API_BASE_URL, DEFAULT_TIMEOUT_MS } from '../api/http'

/**
 * 设置页（E.2-C2 + E.24-A）。
 *
 * 上半部分只读展示构建/运行配置；下半部分提供"个人模型密钥（BYOK）"管理：
 * 平台不承担模型 token 成本，也不把简历数据转发到平台密钥。
 *
 * 安全边界：任何响应都不回显明文密钥（只有 keyHint 末四位）；密钥只在提交瞬间
 * 进入内存，页面不持久化、不打印。
 */

const provider = 'openai_compatible'
const form = reactive({
  baseUrl: '',
  model: '',
  apiKey: ''
})
const presetLabel = ref('自定义')
const loading = ref(false)
const testing = ref(false)
const saving = ref(false)
const credential = ref<AiCredentialView | null>(null)
const featureUnavailable = ref(false)
const loadError = ref<string | null>(null)

const rows = computed(() => [
  { label: 'API 基础路径', value: API_BASE_URL },
  { label: '请求超时', value: `${DEFAULT_TIMEOUT_MS} ms` },
  { label: '认证方式', value: 'JWT access token（内存中）+ HttpOnly refresh cookie' },
  { label: '会话恢复', value: '刷新页面时通过 refresh cookie 轮换恢复' },
  { label: '模型调用', value: '用户自带 API Key（BYOK）；未配置时不调用外部模型' }
])

/** 运行配置属技术信息，默认收起（空数组 = 全部折叠）。 */
const runtimeOpen = ref<string[]>([])

const configured = computed(() => credential.value?.configured === true)

function applyPreset(label: string): void {
  presetLabel.value = label
  const preset = PROVIDER_PRESETS.find((item) => item.label === label)
  form.baseUrl = preset?.baseUrl ?? ''
}

function fillFromSaved(): void {
  const saved = credential.value
  if (!saved?.configured) {
    return
  }
  form.baseUrl = saved.baseUrl ?? ''
  form.model = saved.model ?? ''
  form.apiKey = ''
}

async function loadCredential(): Promise<void> {
  loading.value = true
  loadError.value = null
  featureUnavailable.value = false
  try {
    credential.value = await getAiCredential()
    fillFromSaved()
  } catch (error) {
    const apiError = error instanceof ApiError ? error : ApiError.from(error)
    if (apiError.code === 50101 || apiError.code === 50103) {
      featureUnavailable.value = true
    } else {
      loadError.value = apiError.message
    }
  } finally {
    loading.value = false
  }
}

function payload(): AiCredentialRequest {
  return {
    provider,
    baseUrl: form.baseUrl.trim(),
    model: form.model.trim(),
    apiKey: form.apiKey
  }
}

function validate(requireKey: boolean): string | null {
  if (!form.baseUrl.trim()) {
    return '请填写模型服务地址（Base URL）'
  }
  if (!form.model.trim()) {
    return '请填写模型名'
  }
  if (requireKey && !form.apiKey.trim() && !configured.value) {
    return '首次配置必须填写 API Key'
  }
  return null
}

async function onTest(): Promise<void> {
  const problem = validate(true)
  if (problem) {
    ElMessage.warning(problem)
    return
  }
  testing.value = true
  try {
    const result = await testAiCredential(payload())
    if (result.ok) {
      ElMessage.success(`连接正常（${result.latencyMs}ms，模型 ${result.model}）`)
    } else {
      ElMessage.error(result.message)
    }
  } catch (error) {
    ElMessage.error((error instanceof ApiError ? error : ApiError.from(error)).message)
  } finally {
    testing.value = false
  }
}

async function onSave(): Promise<void> {
  const problem = validate(true)
  if (problem) {
    ElMessage.warning(problem)
    return
  }
  saving.value = true
  try {
    credential.value = await saveAiCredential(payload())
    fillFromSaved()
    ElMessage.success('已保存；密钥仅加密存储，不会回显')
  } catch (error) {
    ElMessage.error((error instanceof ApiError ? error : ApiError.from(error)).message)
  } finally {
    saving.value = false
  }
}

async function onDelete(): Promise<void> {
  try {
    await ElMessageBox.confirm(
      '删除后将无法再使用个人模型密钥进行语义核验，需重新配置。确定删除吗？',
      '删除模型密钥',
      { type: 'warning', confirmButtonText: '删除', cancelButtonText: '取消' }
    )
  } catch {
    return
  }
  try {
    credential.value = await deleteAiCredential()
    form.apiKey = ''
    ElMessage.success('已删除')
  } catch (error) {
    ElMessage.error((error instanceof ApiError ? error : ApiError.from(error)).message)
  }
}

function formatTime(value: string | null): string {
  if (!value) {
    return '—'
  }
  return new Date(value).toLocaleString()
}

onMounted(loadCredential)
</script>

<template>
  <section class="page">
    <header class="page-head">
      <h1 class="page-title">设置</h1>
      <p class="page-sub">管理你自己的 AI 模型密钥。</p>
    </header>

    <el-card shadow="never" class="page-card runtime-card">
      <el-collapse v-model="runtimeOpen">
        <el-collapse-item name="runtime" title="运行配置（技术信息）">
          <el-descriptions :column="1" border>
            <el-descriptions-item v-for="row in rows" :key="row.label" :label="row.label">
              {{ row.value }}
            </el-descriptions-item>
          </el-descriptions>
        </el-collapse-item>
      </el-collapse>
    </el-card>

    <el-card v-loading="loading" shadow="never" class="page-card">
      <template #header>
        <span>AI 模型密钥（自带 Key）</span>
      </template>

      <el-alert
        v-if="featureUnavailable"
        type="info"
        :closable="false"
        show-icon
        title="个人模型密钥功能未启用"
        description="当前部署未开启 BYOK。管理员启用后即可在此添加你自己的模型 API Key。"
        class="mb"
      />

      <el-alert
        v-else-if="loadError"
        type="warning"
        :closable="false"
        show-icon
        :title="loadError"
        class="mb"
      />

      <template v-else>
        <el-alert
          type="info"
          :closable="false"
          show-icon
          title="你的 Key，你的账单"
          description="密钥仅用于你本人发起的请求，加密保存在服务器且不回显；模型费用在你与服务商之间结算。平台不代付、不转发到平台密钥。"
          class="mb"
        />

        <el-form label-position="top" @submit.prevent>
          <el-form-item label="服务商预设">
            <el-select
              :model-value="presetLabel"
              style="width: 220px"
              @change="applyPreset"
            >
              <el-option
                v-for="preset in PROVIDER_PRESETS"
                :key="preset.label"
                :label="preset.label"
                :value="preset.label"
              />
            </el-select>
          </el-form-item>

          <el-form-item label="模型服务地址（Base URL，仅公网 HTTPS）">
            <el-input
              v-model="form.baseUrl"
              placeholder="https://api.deepseek.com/v1"
              clearable
            />
          </el-form-item>

          <el-form-item label="模型名">
            <el-input v-model="form.model" placeholder="deepseek-chat" clearable />
          </el-form-item>

          <el-form-item :label="configured ? 'API Key（留空则沿用已保存密钥）' : 'API Key'">
            <el-input
              v-model="form.apiKey"
              type="password"
              show-password
              autocomplete="new-password"
              placeholder="sk-..."
            />
          </el-form-item>

          <el-form-item>
            <el-button type="primary" :loading="saving" @click="onSave">保存</el-button>
            <el-button :loading="testing" @click="onTest">测试连接</el-button>
            <el-button v-if="configured" type="danger" plain @click="onDelete">删除</el-button>
          </el-form-item>
        </el-form>

        <el-divider />

        <div v-if="configured" class="credential-state">
          <el-descriptions :column="1" border size="small">
            <el-descriptions-item label="状态">
              <el-tag :type="credential?.status === 'invalid' ? 'danger' : 'success'" size="small">
                {{ credential?.status === 'invalid' ? '密钥无效' : '已配置' }}
              </el-tag>
            </el-descriptions-item>
            <el-descriptions-item label="模型">{{ credential?.model }}</el-descriptions-item>
            <el-descriptions-item label="密钥尾号">{{ credential?.keyHint }}</el-descriptions-item>
            <el-descriptions-item label="上次验证">
              {{ formatTime(credential?.lastVerifiedAt ?? null) }}
            </el-descriptions-item>
            <el-descriptions-item label="更新时间">
              {{ formatTime(credential?.updatedAt ?? null) }}
            </el-descriptions-item>
          </el-descriptions>
        </div>
        <el-alert
          v-else
          type="warning"
          :closable="false"
          show-icon
          title="尚未配置个人模型密钥"
          description="语义核验等需要模型的能力将不可用。请填写服务地址、模型名与 API Key 后保存。"
        />
      </template>
    </el-card>
  </section>
</template>

<style scoped>
.page {
  display: flex;
  flex-direction: column;
  gap: 16px;
}

.page-head {
  display: flex;
  flex-direction: column;
  gap: 4px;
}

.page-title {
  margin: 0;
  font-size: 20px;
}

.page-sub {
  margin: 0;
  color: var(--el-text-color-secondary);
  font-size: 13px;
}

.page-card {
  width: 100%;
}

.runtime-card :deep(.el-collapse-item__header) {
  font-size: 13.5px;
  font-weight: 600;
  color: var(--el-text-color-secondary);
}

.mb {
  margin-bottom: 16px;
}

.credential-state {
  margin-top: 4px;
}
</style>
