<script setup lang="ts">
import { computed, onBeforeUnmount, onMounted, reactive, ref } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { ElMessage } from 'element-plus'

import { ApiError } from '../api/errors'
import { ensureApplicationForJob } from '../api/applications'
import { getAccessToken, refreshSession } from '../api/auth'
import { useAuthStore } from '../stores/auth'
import {
  createJob,
  extractJdFile,
  getJob,
  importJdFromUrl,
  importRemoteOkJob,
  listJobs,
  searchRemoteOkJobs,
  updateJob,
  updateJobStatus,
  type JobDetail,
  type JobSourceCandidate,
  type JobSourceSearchResult,
  type JobSummary,
  type JobWritePayload
} from '../api/jobs'

/**
 * 职位管理页（E.3-B）。
 *
 * 真实链路：登录 → 粘贴 JD 或从 PDF/DOCX/TXT 提取文本 → 用户核对后保存 →
 * 列表 → 详情（含原始 JD 与字段来源）→ 编辑（PUT 整体替换）→ 状态维护。
 *
 * 诚实边界：全部字段由用户输入/确认（provenance=user_edit）；文件只做文本提取，
 * 不保存原件、不直接创建职位；不接入任何招聘平台、不做自动采集/自动投递。
 */

const auth = useAuthStore()
const router = useRouter()
const route = useRoute()

type PageState = 'loading' | 'ready' | 'unauthenticated' | 'unavailable' | 'error'
const pageState = ref<PageState>('loading')
const pageError = ref<string | null>(null)

const page = ref(1)
const pageSize = ref(20)
const total = ref(0)
const totalPages = ref(0)
const sort = ref('createdAt,desc')
const statusFilter = ref<string>('')
/** E.11 / E11-2：关键词（职位名/公司名），由后端过滤，前端不做全量过滤。 */
const keyword = ref('')
const jobs = ref<JobSummary[]>([])
const listLoading = ref(false)
const listError = ref<string | null>(null)

const selected = ref<JobDetail | null>(null)
const detailLoading = ref(false)
const detailError = ref<string | null>(null)

const showCreate = ref(false)
const createForm = reactive({
  title: '',
  company: '',
  location: '',
  salaryText: '',
  jdText: '',
  sourcePlatform: '',
  sourceUrl: ''
})
const creating = ref(false)
const createNotice = ref<{ type: 'success' | 'error' | 'warning'; text: string } | null>(null)
/** JD 文件提取状态（只提取文本，不创建职位）。 */
const jdExtracting = ref(false)
const jdFileNotice = ref<{ type: 'success' | 'error' | 'warning'; text: string } | null>(null)
/** JD 链接导入状态（只提取文本，不创建职位）。 */
const jdUrl = ref('')
const jdUrlImporting = ref(false)
/** P1-6：公开职位源（RemoteOK）搜索/导入状态。列表为关键词粗排，不是正式匹配分。 */
const sourceKeywords = ref('')
const sourceSearching = ref(false)
const sourceImportingId = ref<string | null>(null)
const sourceResult = ref<JobSourceSearchResult | null>(null)
const sourceNotice = ref<{ type: 'success' | 'error' | 'warning'; text: string } | null>(null)

/**
 * E.15 / E15-1：从职位列表进入材料工作区。
 *
 * 与职位详情、匹配结果一致，复用 E.11 的 by-job 幂等入口取用同一份申请，
 * 不重复创建 Application、不自动生成材料、不自动批准或投递。
 */
const ensuringJobId = ref<number | null>(null)

async function enterMaterialsWorkspace(jobId: number): Promise<void> {
  if (ensuringJobId.value !== null) return
  ensuringJobId.value = jobId
  try {
    const ensured = await ensureApplicationForJob(jobId)
    await router.push(`/applications/${ensured.applicationId}`)
  } catch (error) {
    ElMessage.error(error instanceof ApiError ? error.toDisplayText() : '进入材料工作区失败')
  } finally {
    ensuringJobId.value = null
  }
}

const editForm = reactive({
  title: '',
  company: '',
  location: '',
  salaryText: '',
  jdText: '',
  sourcePlatform: '',
  sourceUrl: '',
  lifecycleStatus: 'active'
})
const saving = ref(false)
const saveNotice = ref<{ type: 'success' | 'error' | 'warning'; text: string } | null>(null)

const STATUSES = [
  { value: 'active', label: '进行中' },
  { value: 'closed', label: '已关闭' },
  { value: 'unknown', label: '未知' }
]

onMounted(async () => {
  // 插件导入：目标标签可能已停在 /jobs，仅 hash 变化不会重新加载页面，
  // 因此额外监听 hashchange 来触发导入。
  window.addEventListener('hashchange', consumeImportParam)
  if (getAccessToken() === null) {
    const restored = await refreshSession()
    if (!restored) {
      pageState.value = 'unauthenticated'
      return
    }
  }
  try {
    await auth.loadCurrentUser()
    pageState.value = 'ready'
    await loadList()
    consumeImportParam()
  } catch (error) {
    pageState.value = error instanceof ApiError && error.httpStatus === 503 ? 'unavailable' : 'error'
    pageError.value = error instanceof ApiError ? error.toDisplayText() : '身份加载失败'
  }
})

onBeforeUnmount(() => {
  window.removeEventListener('hashchange', consumeImportParam)
})

async function loadList(): Promise<void> {
  listLoading.value = true
  listError.value = null
  try {
    const result = await listJobs({
      page: page.value,
      pageSize: pageSize.value,
      sort: sort.value,
      status: statusFilter.value || undefined,
      keyword: keyword.value.trim().length === 0 ? undefined : keyword.value.trim()
    })
    jobs.value = result.items
    total.value = result.total
    totalPages.value = result.totalPages
  } catch (error) {
    listError.value = error instanceof ApiError ? error.toDisplayText() : '职位列表加载失败'
  } finally {
    listLoading.value = false
  }
}

function changePage(next: number): void {
  if (next < 1 || (totalPages.value > 0 && next > totalPages.value)) {
    return
  }
  page.value = next
  void loadList()
}

function applyStatusFilter(): void {
  page.value = 1
  void loadList()
}

/** E.11：关键词检索（回车或点"搜索"）；清空后重置到第一页。 */
function applyKeyword(): void {
  page.value = 1
  void loadList()
}

function clearKeyword(): void {
  keyword.value = ''
  page.value = 1
  void loadList()
}

/** 接收浏览器插件 `#import=<json>` 的职位数据并预填表单（用户核对后保存）。 */
function consumeImportParam(): void {
  const hash = route.hash
  if (!hash.startsWith('#import=')) {
    return
  }
  let raw = hash.slice('#import='.length)
  try {
    raw = decodeURIComponent(raw)
  } catch {
    // 保留原始字符串，交给下方 JSON.parse 报错
  }
  if (raw.length === 0) {
    return
  }
  const clip = (value: unknown, max: number): string => {
    const s = typeof value === 'string' ? value : ''
    return s.length > max ? s.slice(0, max) : s
  }
  try {
    const data = JSON.parse(raw) as Record<string, unknown>
    createForm.title = clip(data.title, 255)
    createForm.company = clip(data.company, 255)
    createForm.location = clip(data.location, 255)
    createForm.salaryText = clip(data.salaryText, 255)
    createForm.jdText = clip(data.jdText, 200000)
    createForm.sourcePlatform = clip(data.sourcePlatform, 32) || 'manual'
    createForm.sourceUrl = clip(data.sourceUrl, 1024)
    createNotice.value = { type: 'success', text: '已从招聘网站导入，请核对后保存' }
  } catch {
    createNotice.value = { type: 'warning', text: '导入数据无效，请手动填写' }
  }
  showCreate.value = true
  // 清除 query，避免刷新后重复导入
  void router.replace({ path: '/jobs' })
}

function openCreate(): void {
  showCreate.value = true
  createNotice.value = null
}

function resetCreateForm(): void {
  createForm.title = ''
  createForm.company = ''
  createForm.location = ''
  createForm.salaryText = ''
  createForm.jdText = ''
  createForm.sourcePlatform = ''
  createForm.sourceUrl = ''
  jdUrl.value = ''
  jdFileNotice.value = null
}

/** 从文件提取 JD 文本；只填入编辑框，由用户核对后再保存。 */
async function onJdFileChange(event: Event): Promise<void> {
  const input = event.target as HTMLInputElement
  const file = input.files?.[0]
  input.value = ''
  if (!file || jdExtracting.value) {
    return
  }
  jdExtracting.value = true
  jdFileNotice.value = null
  try {
    const result = await extractJdFile(file)
    if (result.text.length > 200000) {
      createForm.jdText = result.text.slice(0, 200000)
      jdFileNotice.value = {
        type: 'warning',
        text: `提取文本超过 200000 字符，已截断；请精简后再保存`
      }
    } else {
      createForm.jdText = result.text
      jdFileNotice.value = {
        type: 'success',
        text: `已从 ${file.name} 提取 ${result.text.length} 个字符（${result.fileType}），请核对后保存`
      }
    }
  } catch (error) {
    jdFileNotice.value = {
      type: 'error',
      text: error instanceof ApiError ? error.toDisplayText() : 'JD 文件解析失败'
    }
  } finally {
    jdExtracting.value = false
  }
}

/** 从网页链接导入 JD 文本；只填入编辑框，由用户核对后再保存。 */
async function onJdUrlImport(): Promise<void> {
  const url = jdUrl.value.trim()
  if (!url || jdUrlImporting.value) return
  jdUrlImporting.value = true
  jdFileNotice.value = null
  try {
    const result = await importJdFromUrl(url)
    if (result.text.length > 200000 || result.truncated) {
      createForm.jdText = result.text.slice(0, 200000)
      jdFileNotice.value = {
        type: 'warning',
        text: '页面文本超过 200000 字符，已截断；请精简后再保存'
      }
    } else {
      createForm.jdText = result.text
      jdFileNotice.value = {
        type: 'success',
        text: `已从链接提取 ${result.text.length} 个字符，请核对后保存`
      }
    }
    if (!createForm.sourceUrl.trim()) {
      createForm.sourceUrl = result.sourceUrl
    }
  } catch (error) {
    jdFileNotice.value = {
      type: 'error',
      text: error instanceof ApiError ? error.toDisplayText() : 'JD 链接导入失败'
    }
  } finally {
    jdUrlImporting.value = false
  }
}

/** P1-6：搜索 RemoteOK 公开职位（只读；服务端失败会明确报错，不在前端伪造列表）。 */
async function searchJobSource(): Promise<void> {
  const keywords = sourceKeywords.value.trim()
  if (!keywords || sourceSearching.value) return
  sourceSearching.value = true
  sourceNotice.value = null
  try {
    sourceResult.value = await searchRemoteOkJobs(keywords, 20)
  } catch (error) {
    sourceResult.value = null
    sourceNotice.value = {
      type: 'error',
      text: error instanceof ApiError ? error.toDisplayText() : '职位源搜索失败，请稍后重试'
    }
  } finally {
    sourceSearching.value = false
  }
}

/** P1-6：把粗排候选导入为当前用户的职位（复用既有创建校验/去重；不自动投递）。 */
async function importSourceCandidate(candidate: JobSourceCandidate): Promise<void> {
  if (sourceImportingId.value !== null) return
  sourceImportingId.value = candidate.candidateId
  sourceNotice.value = null
  try {
    const created = await importRemoteOkJob(candidate.candidateId)
    sourceNotice.value = {
      type: 'success',
      text: `已导入为职位 #${created.id}「${created.title}」（${created.company}）；`
        + '可在下方列表查看，并到「职位匹配」发起正式匹配（不会自动创建匹配或投递）。'
    }
    await loadList()
  } catch (error) {
    sourceNotice.value = {
      type: 'error',
      text: error instanceof ApiError ? error.toDisplayText() : '导入失败，请稍后重试'
    }
  } finally {
    sourceImportingId.value = null
  }
}

function toPayload(source: typeof createForm): JobWritePayload {
  const text = (value: string) => (value.trim().length === 0 ? null : value.trim())
  return {
    title: source.title.trim(),
    company: source.company.trim(),
    location: text(source.location),
    salaryText: text(source.salaryText),
    jdText: source.jdText.trim(),
    sourcePlatform: text(source.sourcePlatform),
    sourceUrl: text(source.sourceUrl)
  }
}

async function submitCreate(): Promise<void> {
  if (creating.value) {
    return
  }
  if (!createForm.title.trim() || !createForm.company.trim() || !createForm.jdText.trim()) {
    createNotice.value = { type: 'warning', text: '职位名称、公司名称与原始职位描述为必填' }
    return
  }
  creating.value = true
  createNotice.value = null
  try {
    const detail = await createJob(toPayload(createForm))
    createNotice.value = { type: 'success', text: '保存成功' }
    showCreate.value = false
    resetCreateForm()
    await loadList()
    openJob(detail.id)
  } catch (error) {
    // 失败保留输入
    const display = error instanceof ApiError ? error.toDisplayText() : '保存失败'
    const type = error instanceof ApiError && error.httpStatus === 503 ? 'warning' : 'error'
    createNotice.value = { type, text: `保存失败，已保留输入：${display}` }
  } finally {
    creating.value = false
  }
}

async function openJob(jobId: number): Promise<void> {
  detailLoading.value = true
  detailError.value = null
  saveNotice.value = null
  try {
    const detail = await getJob(jobId)
    selected.value = detail
    editForm.title = detail.title
    editForm.company = detail.company
    editForm.location = detail.location ?? ''
    editForm.salaryText = detail.salaryText ?? ''
    editForm.jdText = detail.jdText ?? ''
    editForm.sourcePlatform = detail.sourcePlatform
    editForm.sourceUrl = detail.sourceUrl ?? ''
    editForm.lifecycleStatus = detail.lifecycleStatus
  } catch (error) {
    selected.value = null
    detailError.value = error instanceof ApiError ? error.toDisplayText() : '职位详情加载失败'
  } finally {
    detailLoading.value = false
  }
}

async function saveEdits(): Promise<void> {
  if (!selected.value || saving.value) {
    return
  }
  if (!editForm.title.trim() || !editForm.company.trim() || !editForm.jdText.trim()) {
    saveNotice.value = { type: 'warning', text: '职位名称、公司名称与原始职位描述为必填' }
    return
  }
  saving.value = true
  saveNotice.value = null
  try {
    const payload = { ...toPayload(editForm), lifecycleStatus: editForm.lifecycleStatus }
    const detail = await updateJob(selected.value.id, payload)
    selected.value = detail
    saveNotice.value = { type: 'success', text: '已保存（服务器已确认）' }
    await loadList()
  } catch (error) {
    const display = error instanceof ApiError ? error.toDisplayText() : '保存失败'
    const type = error instanceof ApiError && error.httpStatus === 503 ? 'warning' : 'error'
    saveNotice.value = { type, text: `保存失败，已保留输入：${display}` }
  } finally {
    saving.value = false
  }
}

async function changeStatus(status: string): Promise<void> {
  if (!selected.value) {
    return
  }
  try {
    const detail = await updateJobStatus(selected.value.id, status)
    selected.value = detail
    editForm.lifecycleStatus = detail.lifecycleStatus
    saveNotice.value = { type: 'success', text: `状态已更新为 ${detail.lifecycleStatus}` }
    await loadList()
  } catch (error) {
    saveNotice.value = {
      type: 'error',
      text: error instanceof ApiError ? error.toDisplayText() : '状态更新失败'
    }
  }
}

const statusTagType = (status: string): 'success' | 'info' | 'warning' =>
  status === 'active' ? 'success' : status === 'closed' ? 'info' : 'warning'

const statusLabel = (status: string): string =>
  STATUSES.find((item) => item.value === status)?.label ?? status

const sourceLabel = (sourceType: string): string =>
  sourceType === 'user_edit' ? '用户输入' : sourceType === 'platform' ? '平台' : 'AI 推断'

/** 来源平台展示：manual 是未填写时的默认占位，显示为「手动录入」，其它自由输入原样显示。 */
const sourcePlatformText = (value: string): string =>
  value === 'manual' ? '手动录入' : value

/** ISO 时间 → 本地可读时间；空值回退为 —，非法值原样返回。 */
function formatTime(value: string | null | undefined): string {
  if (!value) return '—'
  const date = new Date(value)
  return Number.isNaN(date.getTime()) ? value : date.toLocaleString()
}

const canPrev = computed(() => page.value > 1)
const canNext = computed(() => totalPages.value > 0 && page.value < totalPages.value)
</script>

<template>
  <section class="page">
    <header class="page-head">
      <h1 class="page-title">职位管理</h1>
      <p class="page-sub">手动粘贴职位描述并保存；岗位数据仅属于你自己，不接入任何招聘平台。</p>
    </header>

    <el-card v-if="pageState === 'loading'" shadow="never" class="page-card">
      <el-skeleton :rows="3" animated />
    </el-card>

    <el-alert v-else-if="pageState === 'unauthenticated'" type="info" :closable="false" show-icon
      title="尚未登录" description="职位数据属于用户私有数据，需要登录后访问。">
      <el-button type="primary" size="small" class="mt8"
        @click="router.push({ name: 'login', query: { redirect: route.fullPath } })">去登录</el-button>
    </el-alert>

    <el-alert v-else-if="pageState === 'unavailable'" type="warning" :closable="false" show-icon
      title="认证服务暂时不可用" :description="pageError ?? undefined" />

    <el-alert v-else-if="pageState === 'error'" type="error" :closable="false" show-icon
      title="加载失败" :description="pageError ?? undefined" />

    <template v-else>
      <!-- P1-6：公开职位源（RemoteOK）——只读搜索 + 关键词粗排 + 导入为职位；不自动投递 -->
      <el-card shadow="never" class="page-card source-card">
        <template #header>
          <div class="card-head">
            <span>从公开职位源找职位（RemoteOK）</span>
            <div class="head-actions">
              <el-input v-model="sourceKeywords" size="small" clearable maxlength="120"
                class="keyword-input" placeholder="关键词，如 java、backend、python（最多 3 个）"
                @keyup.enter="searchJobSource" />
              <el-button size="small" type="primary" :loading="sourceSearching"
                :disabled="!sourceKeywords.trim() || sourceSearching" @click="searchJobSource">
                搜索职位
              </el-button>
            </div>
          </div>
        </template>
        <p class="hint source-hint">
          数据来自 RemoteOK 公开职位接口（只读）；列表按关键词命中粗排（标题/标签/描述），
          <strong>不是正式匹配分</strong>。点「导入为职位」后写入你的职位库，再到「职位匹配」发起正式匹配；
          不会自动投递。
        </p>
        <el-alert v-if="sourceNotice" class="mb8" :type="sourceNotice.type" :closable="false"
          show-icon :title="sourceNotice.text" />
        <template v-if="sourceResult">
          <p class="hint">
            关键词：{{ sourceResult.keywords.join('、') }} · 拉取 {{ sourceResult.fetchedCount }} 条 ·
            命中 {{ sourceResult.returnedCount }} 条
            <template v-if="sourceResult.candidates.length < sourceResult.returnedCount">
              （展示前 {{ sourceResult.candidates.length }} 条）
            </template>
          </p>
          <el-table v-if="sourceResult.candidates.length > 0" :data="sourceResult.candidates"
            size="small" border>
            <el-table-column label="职位 · 公司" min-width="220">
              <template #default="{ row }">
                <div class="source-title">{{ row.title }}</div>
                <div class="hint-inline source-sub">
                  {{ row.company }}<template v-if="row.location"> · {{ row.location }}</template>
                </div>
              </template>
            </el-table-column>
            <el-table-column label="薪资 / 标签" min-width="180">
              <template #default="{ row }">
                <div v-if="row.salaryText" class="hint">{{ row.salaryText }}</div>
                <div class="source-tags">
                  <el-tag v-for="tag in row.tags.slice(0, 6)" :key="tag" size="small" effect="plain">
                    {{ tag }}
                  </el-tag>
                </div>
              </template>
            </el-table-column>
            <el-table-column label="粗排（非正式匹配分）" width="170">
              <template #default="{ row }">
                <div class="hint">命中：{{ row.matchedKeywords.join('、') }}</div>
                <div class="hint">粗排分 {{ row.roughScore }}</div>
              </template>
            </el-table-column>
            <el-table-column label="操作" width="130">
              <template #default="{ row }">
                <el-button size="small" type="primary" plain
                  :loading="sourceImportingId === row.candidateId"
                  :disabled="sourceImportingId !== null"
                  @click="importSourceCandidate(row)">
                  导入为职位
                </el-button>
              </template>
            </el-table-column>
          </el-table>
          <el-empty v-else
            description="没有命中关键词的职位，换个英文关键词试试（如 java / python / backend / remote）" />
          <p class="hint">{{ sourceResult.notice }}</p>
        </template>
      </el-card>

      <el-card shadow="never" class="page-card">
        <template #header>
          <div class="card-head">
            <span>我的职位（{{ total }}）</span>
            <div class="head-actions">
              <el-input v-model="keyword" size="small" placeholder="搜索职位名 / 公司"
                clearable class="keyword-input" maxlength="100"
                @keyup.enter="applyKeyword" @clear="clearKeyword" />
              <el-button size="small" :loading="listLoading" @click="applyKeyword">搜索</el-button>
              <el-select v-model="statusFilter" size="small" placeholder="全部状态" clearable
                class="status-select" @change="applyStatusFilter">
                <el-option v-for="item in STATUSES" :key="item.value" :label="item.label"
                  :value="item.value" />
              </el-select>
              <el-button size="small" @click="loadList">刷新</el-button>
              <el-button size="small" type="primary" @click="openCreate">新增职位</el-button>
            </div>
          </div>
        </template>

        <el-alert v-if="listError" type="error" :closable="false" show-icon :title="listError" />
        <el-empty v-if="!listLoading && jobs.length === 0"
          :description="keyword.trim().length > 0
            ? `没有匹配「${keyword.trim()}」的职位`
            : '还没有职位，点击“新增职位”粘贴一份 JD'" />
        <el-table v-else :data="jobs" size="small" border v-loading="listLoading"
          @row-click="(row: JobSummary) => openJob(row.id)">
          <el-table-column prop="title" label="职位名称" min-width="150" />
          <el-table-column prop="company" label="公司" min-width="140" />
          <el-table-column label="地点" width="110">
            <template #default="{ row }">{{ row.location ?? '—' }}</template>
          </el-table-column>
          <el-table-column label="状态" width="100">
            <template #default="{ row }">
              <el-tag size="small" :type="statusTagType(row.lifecycleStatus)">
                {{ statusLabel(row.lifecycleStatus) }}
              </el-tag>
            </template>
          </el-table-column>
          <el-table-column prop="createdAt" label="创建时间" width="200">
            <template #default="{ row }">{{ formatTime(row.createdAt) }}</template>
          </el-table-column>
          <el-table-column label="操作" width="150">
            <template #default="{ row }">
              <el-button size="small" link type="primary" @click.stop="openJob(row.id)">详情</el-button>
            <!-- E.15 / E15-1：复用 by-job 幂等入口，不重复创建 Application -->
            <el-button size="small" link type="primary"
              :loading="ensuringJobId === row.id"
              @click.stop="enterMaterialsWorkspace(row.id)">
              材料工作区
            </el-button>
            </template>
          </el-table-column>
        </el-table>

        <div class="pager">
          <el-button size="small" :disabled="!canPrev" @click="changePage(page - 1)">上一页</el-button>
          <span class="pager-text">第 {{ page }} / {{ Math.max(totalPages, 1) }} 页</span>
          <el-button size="small" :disabled="!canNext" @click="changePage(page + 1)">下一页</el-button>
        </div>
      </el-card>

      <!-- 新增 -->
      <el-card v-if="showCreate" shadow="never" class="page-card">
        <template #header>
          <div class="card-head">
            <span>新增职位（粘贴或上传 JD）</span>
            <el-button size="small" plain @click="showCreate = false">取消</el-button>
          </div>
        </template>
        <el-form label-position="top">
          <el-form-item label="职位名称（必填，≤255）">
            <el-input v-model="createForm.title" maxlength="255" show-word-limit />
          </el-form-item>
          <el-form-item label="公司名称（必填，≤255）">
            <el-input v-model="createForm.company" maxlength="255" show-word-limit />
          </el-form-item>
          <div class="grid-2">
            <el-form-item label="工作地点（≤255）">
              <el-input v-model="createForm.location" maxlength="255" />
            </el-form-item>
            <el-form-item label="薪资（文本，≤255）">
              <el-input v-model="createForm.salaryText" maxlength="255" />
            </el-form-item>
          </div>
          <el-form-item label="从文件导入 JD（可选）">
            <div class="jd-upload-row">
              <input type="file" accept=".pdf,.docx,.txt" :disabled="jdExtracting"
                @change="onJdFileChange" />
              <span class="hint">
                {{ jdExtracting ? '正在提取文本…' : '支持 PDF/DOCX/TXT，≤10 MB；只提取文本，保存前可修改' }}
              </span>
            </div>
          </el-form-item>
          <el-form-item label="或从网页链接导入 JD（可选）">
            <div class="jd-upload-row">
              <el-input v-model="jdUrl" maxlength="2048" style="max-width: 420px"
                placeholder="https://…（公开职位页）" :disabled="jdUrlImporting" />
              <el-button :loading="jdUrlImporting"
                :disabled="jdUrlImporting || !jdUrl.trim()" @click="onJdUrlImport">
                抓取
              </el-button>
              <span class="hint">
                {{ jdUrlImporting ? '正在抓取网页…' : '抓取公开网页正文（拒绝内网地址）；只提取文本，保存前可修改' }}
              </span>
            </div>
          </el-form-item>
          <el-alert v-if="jdFileNotice" class="mb8" :type="jdFileNotice.type" :closable="false"
            show-icon :title="jdFileNotice.text" />
          <el-form-item label="原始职位描述（必填，≤200000 字符）">
            <el-input v-model="createForm.jdText" type="textarea" :rows="10" maxlength="200000"
              show-word-limit placeholder="粘贴完整 JD，或从文件导入" />
          </el-form-item>
          <div class="grid-2">
            <el-form-item label="来源平台（可选，最多 32 字；留空记为「手动录入」）">
              <el-input v-model="createForm.sourcePlatform" maxlength="32" placeholder="如：boss / 猎聘 / 内推" />
            </el-form-item>
            <el-form-item label="来源链接（可选）">
              <el-input v-model="createForm.sourceUrl" maxlength="1024" />
            </el-form-item>
          </div>
        </el-form>
        <el-alert v-if="createNotice" class="mt8" :type="createNotice.type" :closable="false"
          show-icon :title="createNotice.text" />
        <div class="actions">
          <el-button type="primary" :loading="creating" @click="submitCreate">
            {{ creating ? '保存中…' : '保存职位' }}
          </el-button>
          <el-button :disabled="creating" @click="resetCreateForm">清空</el-button>
        </div>
      </el-card>

      <!-- 详情 / 编辑 -->
      <el-card v-if="selected" shadow="never" class="page-card" v-loading="detailLoading">
        <template #header>
          <div class="card-head">
            <span>
              {{ selected.title }}
              <el-tag size="small" :type="statusTagType(selected.lifecycleStatus)">
                {{ statusLabel(selected.lifecycleStatus) }}
              </el-tag>
            </span>
            <el-button size="small" plain @click="openJob(selected.id)">重新加载</el-button>
            <!-- E.11：完整详情页（含最近匹配与"生成求职材料"入口） -->
            <el-button size="small" type="primary" plain
              @click="router.push(`/jobs/${selected.id}`)">打开详情页（含匹配）</el-button>
          </div>
        </template>

        <el-alert v-if="detailError" type="error" :closable="false" show-icon :title="detailError" />

        <div class="meta">
          <span>公司：{{ selected.company }}</span>
          <span>地点：{{ selected.location ?? '—' }}</span>
          <span>来源：{{ sourcePlatformText(selected.sourcePlatform) }}<template v-if="selected.sourceUrl">（{{ selected.sourceUrl }}）</template></span>
          <span>创建：{{ formatTime(selected.createdAt) }}</span>
        </div>

        <el-form label-position="top">
          <div class="grid-2">
            <el-form-item label="职位名称（必填）">
              <el-input v-model="editForm.title" maxlength="255" show-word-limit />
            </el-form-item>
            <el-form-item label="公司名称（必填）">
              <el-input v-model="editForm.company" maxlength="255" show-word-limit />
            </el-form-item>
          </div>
          <div class="grid-2">
            <el-form-item label="工作地点">
              <el-input v-model="editForm.location" maxlength="255" />
            </el-form-item>
            <el-form-item label="薪资（文本）">
              <el-input v-model="editForm.salaryText" maxlength="255" />
            </el-form-item>
          </div>
          <el-form-item label="原始职位描述（必填，≤200000 字符）">
            <el-input v-model="editForm.jdText" type="textarea" :rows="12" maxlength="200000"
              show-word-limit />
          </el-form-item>
          <div class="grid-2">
            <el-form-item label="来源平台">
              <el-input v-model="editForm.sourcePlatform" maxlength="32" />
            </el-form-item>
            <el-form-item label="来源链接">
              <el-input v-model="editForm.sourceUrl" maxlength="1024" />
            </el-form-item>
          </div>
          <el-form-item label="状态">
            <el-select v-model="editForm.lifecycleStatus" class="status-select"
              @change="(value: string) => changeStatus(value)">
              <el-option v-for="item in STATUSES" :key="item.value" :label="item.label"
                :value="item.value" />
            </el-select>
            <span class="hint-inline">状态修改会立即保存，并记录来源变更</span>
          </el-form-item>
        </el-form>

        <el-alert v-if="saveNotice" class="mt8" :type="saveNotice.type" :closable="false"
          show-icon :title="saveNotice.text" />

        <div class="actions">
          <el-button type="primary" :loading="saving" @click="saveEdits">
            {{ saving ? '保存中…' : '保存修改' }}
          </el-button>
        </div>

        <el-divider content-position="left">字段来源（provenance）</el-divider>
        <el-table :data="selected.provenance" size="small" border>
          <el-table-column prop="field" label="字段" width="140" />
          <el-table-column label="来源" width="110">
            <template #default="{ row }">
              <el-tag size="small" :type="row.sourceType === 'user_edit' ? 'success' : 'warning'">
                {{ sourceLabel(row.sourceType) }}
              </el-tag>
            </template>
          </el-table-column>
          <el-table-column prop="sourceRef" label="来源引用" min-width="180" />
          <el-table-column prop="versionNo" label="版本" width="70" />
          <el-table-column prop="changedAt" label="变更时间" width="200">
            <template #default="{ row }">{{ formatTime(row.changedAt) }}</template>
          </el-table-column>
        </el-table>
        <p class="hint">
          本页所有字段均由你输入（来源类型固定为“用户输入”）；系统不接入招聘平台，
          不会把任何字段标记为平台验证结果。
        </p>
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
  gap: 8px;
  flex-wrap: wrap;
}

.jd-upload-row {
  display: flex;
  align-items: center;
  gap: 12px;
  flex-wrap: wrap;
}

.mb8 {
  margin-bottom: 8px;
}

.head-actions {
  display: flex;
  gap: 8px;
  align-items: center;
  flex-wrap: wrap;
}

/* E.11：关键词搜索框（与状态筛选并排，窄屏换行） */
.keyword-input {
  width: 190px;
}

.status-select {
  width: 140px;
}

.grid-2 {
  display: grid;
  grid-template-columns: 1fr 1fr;
  gap: 12px;
}

.meta {
  display: flex;
  flex-wrap: wrap;
  gap: 16px;
  margin: 4px 0 12px;
  font-size: 12px;
  color: var(--el-text-color-secondary);
}

.pager {
  display: flex;
  align-items: center;
  gap: 12px;
  margin-top: 12px;
}

.pager-text {
  font-size: 12px;
  color: var(--el-text-color-secondary);
}

.actions {
  display: flex;
  gap: 8px;
  margin-top: 12px;
}

.mt8 {
  margin-top: 8px;
}

.hint {
  margin: 8px 0 0;
  font-size: 12px;
  color: var(--el-text-color-secondary);
  line-height: 1.7;
}

.hint-inline {
  margin-left: 8px;
  font-size: 12px;
  color: var(--el-text-color-secondary);
}

/* P1-6：公开职位源卡片 */
.source-hint {
  margin: 0 0 8px;
}

.source-title {
  font-weight: 600;
}

.source-sub {
  display: block;
  margin-left: 0;
}

.source-tags {
  display: flex;
  flex-wrap: wrap;
  gap: 4px;
  margin-top: 4px;
}
</style>
