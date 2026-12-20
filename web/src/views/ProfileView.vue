<script setup lang="ts">
import { computed, onMounted, reactive, ref } from 'vue'
import { useRouter } from 'vue-router'

import { ApiError } from '../api/errors'
import { getAccessToken, refreshSession } from '../api/auth'
import { useAuthStore } from '../stores/auth'
import { fetchProfile, saveProfile, type ProfilePayload } from '../api/profile'

/**
 * 个人资料页（E.2-B6 → C3 身份接入 → E.2-D2 档案编辑落地）。
 *
 * 页面上并存<b>两个真实资源</b>，刻意不合并（提示词 §七）：
 * 1. **账号**：GET /api/v1/users/me（A-6，email/displayName/status/createdAt）——展示卡；
 * 2. **档案**：GET/PUT /api/v1/users/me/profile（E-1/E-2，E.2-D1 U-1 裁决）——编辑表单。
 *
 * 空值语义（U-7）：字段缺省 / null / 空字符串 = 清空；空数组归一为 null；
 * 响应中的空列表呈现为 null。PUT 是整体替换 + upsert（U-2）：档案不存在时保存即创建。
 * 失败时保留用户输入；只有真实响应才会更新页面状态——不把本地变化当成持久化成功。
 */

const auth = useAuthStore()
const router = useRouter()

type LoadState = 'loading' | 'ready' | 'unauthenticated' | 'error' | 'unavailable'

const loadState = ref<LoadState>('loading')
const loadError = ref<string | null>(null)

/** 进入页面时恢复身份：内存令牌 → /users/me；无令牌 → 先用 refresh cookie 轮换一次。 */
onMounted(async () => {
  if (getAccessToken() === null) {
    const restored = await refreshSession()
    if (!restored) {
      loadState.value = 'unauthenticated'
      return
    }
  }
  try {
    await auth.loadCurrentUser()
    loadState.value = 'ready'
    await loadProfile()
  } catch (error) {
    if (error instanceof ApiError && error.httpStatus === 503) {
      loadState.value = 'unavailable'
    } else {
      loadState.value = 'error'
    }
    loadError.value = error instanceof ApiError ? error.toDisplayText() : '身份加载失败'
  }
})

/** 登出当前设备（A-4，幂等）。 */
async function signOut(): Promise<void> {
  await auth.signOut()
  await router.push({ name: 'login' })
}

const statusTagType = computed(() =>
  auth.user?.status === 'active' ? 'success' : 'danger')

/** 账号状态中文文案（后端枚举 active / disabled → 正常 / 已停用）。 */
const statusText = computed(() => {
  const status = auth.user?.status
  if (status === 'active') return '正常'
  if (status === 'disabled') return '已停用'
  return status ?? ''
})

const createdAtText = computed(() => {
  if (!auth.user?.createdAt) {
    return ''
  }
  return new Date(auth.user.createdAt).toLocaleString()
})

// ---------------- 档案（E-1/E-2，真实读写） ----------------

/** 档案加载状态：loading / ready / missing（40402，尚无档案可首次建档） / error。 */
type ProfileState = 'loading' | 'ready' | 'missing' | 'error'

const profileState = ref<ProfileState>('loading')
const profileError = ref<string | null>(null)
const profileLoadNote = ref<string | null>(null)

/** 编辑器表单。数组用逐项编辑（≤20 项、每项 ≤100 字符，U-4）。 */
const form = reactive({
  headline: '',
  summary: '',
  location: '',
  targetRoles: [] as string[],
  workplacePrefs: [] as string[]
})

const profileLoading = ref(false)
const saving = ref(false)
const saveNotice = ref<{ type: 'success' | 'error' | 'warning'; text: string } | null>(null)

/** 上限常量（与后端 DTO/领域同源，E.2-D1 U-3/U-4）。 */
const LIMITS = {
  headline: 200,
  summary: 2000,
  location: 128,
  listItems: 20,
  listItemLength: 100
} as const

/** 服务器返回值 → 表单（null → 空串 / 空数组，供编辑；保存时再按语义归一）。 */
function applyProfile(profile: ProfilePayload): void {
  form.headline = profile.headline ?? ''
  form.summary = profile.summary ?? ''
  form.location = profile.location ?? ''
  form.targetRoles = [...(profile.targetRoles ?? [])]
  form.workplacePrefs = [...(profile.workplacePrefs ?? [])]
}

async function loadProfile(): Promise<void> {
  profileState.value = 'loading'
  profileError.value = null
  saveNotice.value = null
  try {
    const profile = await fetchProfile()
    applyProfile(profile)
    profileState.value = 'ready'
  } catch (error) {
    if (error instanceof ApiError && error.code === 40402) {
      // U-5：尚无档案不是故障——空表单可编辑，首次保存（PUT）即创建（U-2）
      applyProfile({ headline: null, summary: null, location: null, targetRoles: null, workplacePrefs: null })
      profileState.value = 'missing'
      return
    }
    profileState.value = 'error'
    profileError.value = error instanceof ApiError ? error.toDisplayText() : '档案加载失败'
  }
}

/** 客户端校验（与后端规则同源）；返回空数组 = 通过。 */
const FIELD_LABELS = {
  headline: '一句话标题',
  summary: '自我描述',
  location: '所在地',
  targetRoles: '目标角色',
  workplacePrefs: '工作方式偏好'
} as const

const violations = computed<string[]>(() => {
  const issues: string[] = []
  if (form.headline.length > LIMITS.headline) {
    issues.push(`${FIELD_LABELS.headline}不能超过 ${LIMITS.headline} 字`)
  }
  if (form.summary.length > LIMITS.summary) {
    issues.push(`${FIELD_LABELS.summary}不能超过 ${LIMITS.summary} 字`)
  }
  if (form.location.length > LIMITS.location) {
    issues.push(`${FIELD_LABELS.location}不能超过 ${LIMITS.location} 字`)
  }
  for (const [items, label] of [
    [form.targetRoles, FIELD_LABELS.targetRoles],
    [form.workplacePrefs, FIELD_LABELS.workplacePrefs]
  ] as const) {
    if (items.length > LIMITS.listItems) {
      issues.push(`${label}最多 ${LIMITS.listItems} 项`)
    }
    if (items.some((item) => item.length > LIMITS.listItemLength)) {
      issues.push(`${label}单项不能超过 ${LIMITS.listItemLength} 字`)
    }
    if (items.some((item) => item.trim().length === 0)) {
      issues.push(`${label}不能有空白项`)
    }
  }
  return issues
})

/** 归一化请求体（U-7：空串→null；空数组→null；全部字段显式提交——整体替换，无隐式 PATCH）。 */
function buildPayload() {
  const text = (value: string) => (value.trim().length === 0 ? null : value.trim())
  const list = (items: string[]) => {
    const cleaned = items.map((item) => item.trim()).filter((item) => item.length > 0)
    return cleaned.length === 0 ? null : cleaned
  }
  return {
    headline: text(form.headline),
    summary: text(form.summary),
    location: text(form.location),
    targetRoles: list(form.targetRoles),
    workplacePrefs: list(form.workplacePrefs)
  }
}

async function saveProfileChanges(): Promise<void> {
  if (violations.value.length > 0 || saving.value) {
    return
  }
  saving.value = true
  saveNotice.value = null
  try {
    // 成功：以服务器返回的持久化状态更新页面（不是本地对象当成功）
    const persisted = await saveProfile(buildPayload())
    applyProfile(persisted)
    profileState.value = 'ready'
    saveNotice.value = { type: 'success', text: '已保存' }
  } catch (error) {
    // 失败：保留用户输入（不清空表单），如实反馈
    const display = error instanceof ApiError ? error.toDisplayText() : '保存失败'
    if (error instanceof ApiError && error.httpStatus === 503) {
      saveNotice.value = { type: 'warning', text: `服务暂时不可用，未保存：${display}` }
    } else {
      saveNotice.value = { type: 'error', text: `保存失败，已保留您的输入：${display}` }
    }
  } finally {
    saving.value = false
  }
}

/** 数组字段编辑：增删项（≤20 项由校验提示约束）。 */
function addItem(key: 'targetRoles' | 'workplacePrefs'): void {
  form[key].push('')
}
function removeItem(key: 'targetRoles' | 'workplacePrefs', index: number): void {
  form[key].splice(index, 1)
}
</script>

<template>
  <section class="page">
    <header class="page-head">
      <h1 class="page-title">个人资料</h1>
      <p class="page-sub">
        查看账号信息，编辑并保存你的职业档案。
      </p>
    </header>

    <!-- 身份加载中 -->
    <el-card v-if="loadState === 'loading'" shadow="never" class="page-card">
      <el-skeleton :rows="3" animated />
    </el-card>

    <!-- 未登录 -->
    <el-alert
      v-else-if="loadState === 'unauthenticated'"
      type="info"
      :closable="false"
      show-icon
      title="尚未登录"
      description="本页展示的是真实登录身份；登录后即可回到这里查看当前账号。"
    >
      <el-button type="primary" size="small" class="login-go" @click="router.push({ name: 'login', query: { redirect: '/profile' } })">
        去登录
      </el-button>
    </el-alert>

    <!-- 服务不可用（503）：与"未登录""加载失败"分开呈现 -->
    <el-alert
      v-else-if="loadState === 'unavailable'"
      type="warning"
      :closable="false"
      show-icon
      title="认证服务暂时不可用"
      :description="loadError ?? undefined"
    />

    <!-- 加载失败（非 503） -->
    <el-alert
      v-else-if="loadState === 'error'"
      type="error"
      :closable="false"
      show-icon
      title="身份加载失败"
      :description="loadError ?? undefined"
    />

    <!-- 已登录 -->
    <template v-else-if="loadState === 'ready'">
      <el-card shadow="never" class="page-card">
        <template #header>
          <div class="card-head">
            <span>当前账号</span>
            <el-button size="small" plain type="danger" @click="signOut">登出当前设备</el-button>
          </div>
        </template>

        <el-descriptions :column="1" border>
          <el-descriptions-item label="邮箱">{{ auth.user?.email }}</el-descriptions-item>
          <el-descriptions-item label="展示名">{{ auth.user?.displayName }}</el-descriptions-item>
          <el-descriptions-item label="状态">
            <el-tag :type="statusTagType" size="small">{{ statusText }}</el-tag>
            <span v-if="auth.user?.status === 'disabled'" class="status-note">
              账号已停用；已签发的访问令牌在剩余有效期内（最长 2 小时）仍可用。
            </span>
          </el-descriptions-item>
          <el-descriptions-item label="创建时间">{{ createdAtText }}</el-descriptions-item>
        </el-descriptions>
      </el-card>

      <!-- 档案编辑（真实 E-1/E-2） -->
      <el-card shadow="never" class="page-card" v-loading="profileState === 'loading'">
        <template #header>
          <div class="card-head">
            <span>
              职业档案
              <el-tag v-if="profileState === 'missing'" type="warning" size="small">尚无档案，保存即首次创建</el-tag>
            </span>
            <el-button size="small" plain @click="loadProfile" :disabled="profileState === 'loading'">
              重新加载
            </el-button>
          </div>
        </template>

        <!-- 档案加载失败 -->
        <el-alert
          v-if="profileState === 'error'"
          type="error"
          :closable="false"
          show-icon
          title="档案加载失败"
          :description="profileError ?? undefined"
        >
          <el-button size="small" class="login-go" @click="loadProfile">重试</el-button>
        </el-alert>

        <template v-if="profileState === 'ready' || profileState === 'missing'">
          <p class="hint">
            保存时会提交全部字段并覆盖当前档案，留空的字段会被清空。
            {{ profileState === 'missing' ? '当前尚无档案，保存后将创建。' : '' }}
          </p>

          <el-form label-position="top">
            <el-form-item label="一句话标题（≤200）">
              <el-input v-model="form.headline" maxlength="200" show-word-limit placeholder="例如：后端工程师" />
            </el-form-item>
            <el-form-item label="自我描述（≤2000 字符）">
              <el-input v-model="form.summary" type="textarea" :rows="4" maxlength="2000" show-word-limit
                placeholder="自我描述；留空 = 清空" />
            </el-form-item>
            <el-form-item label="所在地（≤128）">
              <el-input v-model="form.location" maxlength="128" show-word-limit placeholder="例如：重庆" />
            </el-form-item>

            <el-form-item
              v-for="[key, label] in [['targetRoles', '目标角色'], ['workplacePrefs', '工作方式偏好']] as const"
              :key="key" :label="`${label}（≤20 项，每项 ≤100 字符）`">
              <div class="array-editor">
                <div v-for="(item, index) in form[key]" :key="index" class="array-row">
                  <el-input v-model="form[key][index]" maxlength="100" show-word-limit />
                  <el-button size="small" type="danger" plain @click="removeItem(key, index)">删除</el-button>
                </div>
                <el-button size="small" plain :disabled="form[key].length >= 20" @click="addItem(key)">
                  添加一项（{{ form[key].length }}/20）
                </el-button>
              </div>
            </el-form-item>
          </el-form>

          <!-- 校验提示（不阻塞展示，保存被拦截） -->
          <el-alert
            v-if="violations.length > 0"
            class="result" type="warning" :closable="false" show-icon title="输入未通过校验，保存已禁用">
            <ul class="violations">
              <li v-for="item in violations" :key="item">{{ item }}</li>
            </ul>
          </el-alert>

          <!-- 保存结果反馈：成功 / 失败（保留输入） / 503（服务不可用）分开呈现 -->
          <el-alert
            v-if="saveNotice" class="result" :type="saveNotice.type" :closable="false" show-icon
            :title="saveNotice.text" />

          <div class="actions">
            <el-tooltip :content="violations.length > 0 ? '存在未通过校验的输入' : '保存会提交全部字段并覆盖当前档案'"
              placement="top">
              <span>
                <el-button type="primary" :loading="saving" :disabled="violations.length > 0"
                  @click="saveProfileChanges">
                  {{ saving ? '保存中…' : (profileState === 'missing' ? '创建档案' : '保存') }}
                </el-button>
              </span>
            </el-tooltip>
          </div>
        </template>
      </el-card>
    </template>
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

.card-head {
  display: flex;
  justify-content: space-between;
  align-items: center;
}

.status-note {
  margin-left: 8px;
  font-size: 12px;
  color: var(--el-text-color-secondary);
}

.login-go {
  margin-top: 8px;
}

.hint {
  margin: 0 0 12px;
  font-size: 12px;
  color: var(--el-text-color-secondary);
  line-height: 1.7;
}

.array-editor {
  width: 100%;
  display: flex;
  flex-direction: column;
  gap: 8px;
}

.array-row {
  display: flex;
  gap: 8px;
  align-items: center;
}

.array-row .el-input {
  flex: 1;
}

.actions {
  display: flex;
  gap: 8px;
  align-items: center;
}

.result {
  margin-top: 12px;
}

.violations {
  margin: 0;
  padding-left: 18px;
}
</style>
