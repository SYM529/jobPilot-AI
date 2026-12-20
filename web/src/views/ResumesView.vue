<script setup lang="ts">
import { onMounted, ref, watch } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { ElMessageBox } from 'element-plus'

import { ApiError } from '../api/errors'
import { getAccessToken, refreshSession } from '../api/auth'
import { useAuthStore } from '../stores/auth'
import {
  getResume,
  getVersion,
  listResumes,
  listVersionClaims,
  listVersions,
  updateVersionContent,
  uploadResume,
  type ResumeDetail,
  type ResumeSummary,
  type ResumeVersionClaim,
  type ResumeVersionDetail,
  type ResumeVersionSummary
} from '../api/resumes'
import {
  failureReasonText,
  getAiTask,
  getLatestFactExtraction,
  listFactExtractionTasks,
  retryFactExtraction,
  startFactExtractionAsync,
  type AiTaskView,
  type ExtractionTask
} from '../api/factExtraction'
import { confirmClaim, rejectClaim } from '../api/claims'

/**
 * 简历管理页（E.3-A）。
 *
 * 真实链路：上传（multipart）→ 后端存储原件 + 调用 AI 服务解析（架构归属）→
 * 展示解析文本（source=parse）→ 人工修改追加新版本（source=user_edit）。
 *
 * 诚实边界：
 * - 解析失败（parseStatus=failed）如实展示，不显示空白成功；
 * - 保存失败保留用户输入；只有服务器返回的新版本才更新页面；
 * - PDF/DOCX/TXT 解析均由内部 AI 服务完成；失败按 parseStatus=failed 展示并说明。
 */

const auth = useAuthStore()
const router = useRouter()
const route = useRoute()

type PageState = 'loading' | 'ready' | 'unauthenticated' | 'unavailable' | 'error'
const pageState = ref<PageState>('loading')
const pageError = ref<string | null>(null)

const resumes = ref<ResumeSummary[]>([])
const listLoading = ref(false)

const selected = ref<ResumeDetail | null>(null)
const versions = ref<ResumeVersionSummary[]>([])
const detailLoading = ref(false)
const detailError = ref<string | null>(null)

/** 编辑区：内容与来源版本（保存时以该版本为基线追加新版本）。 */
const editorContent = ref('')
const editorVersion = ref<ResumeVersionDetail | null>(null)
const saving = ref(false)
const saveNotice = ref<{ type: 'success' | 'error' | 'warning'; text: string } | null>(null)

/**
 * E.12：当前查看的版本所支撑的事实与证据（只读）。
 *
 * 诚实边界：
 * - 数据全部来自后端 `GET /resumes/{id}/versions/{vid}/claims`，前端不构造 claim/evidence；
 * - 空列表 = 该版本还没有被任何事实引用（不是"解析失败"）；
 * - `pendingIdentity` 的事实不参与匹配/生成，必须与已验证事实分开显示。
 */
const versionClaims = ref<ResumeVersionClaim[]>([])
const claimsLoading = ref(false)
const claimsError = ref<string | null>(null)
const claimsVersionId = ref<number | null>(null)

/** 上传区。 */
const uploadFile = ref<File | null>(null)
const uploadTitle = ref('')
const uploading = ref(false)
const uploadNotice = ref<{ type: 'success' | 'error' | 'warning'; text: string } | null>(null)

/**
 * 事实抽取（E.5-C）：入口在版本历史行；对话框内完成任务状态、
 * 失败原因与重试、候选明细（含原文摘录与定位）、逐条确认/拒绝。
 * 诚实边界：modelStatus=NOT_CONFIGURED 时明示"规则基线抽取，非大模型"；
 * 被拒候选（rejected）没有创建事实，单独列出为"无可靠原文证据"。
 */
const extractionDialogVisible = ref(false)
const extractionTask = ref<ExtractionTask | null>(null)
/** 当前版本的全部任务（新→旧；来自内存实时 + ai_tasks 历史回放）。 */
const extractionTasks = ref<ExtractionTask[]>([])
const extractionVersionId = ref<number | null>(null)
const extractionLoading = ref(false)
/** E.5-D：任务历史为空时的如实提示（可重新发起，不伪造历史）。 */
const extractionHistoryUnavailable = ref(false)
const extractionError = ref<string | null>(null)
const extractionActionNotice = ref<{ type: 'success' | 'error' | 'warning' | 'info'; text: string } | null>(null)
const reviewingClaimId = ref<string | null>(null)

const claimTypeLabels: Record<string, string> = {
  skill: '技能',
  experience: '经历',
  education: '教育',
  project: '项目',
  achievement: '成果',
  certification: '证书'
}

const rejectReasonLabels: Record<string, string> = {
  unknown_category: '未知类别',
  empty_fact_text: '事实文本为空',
  empty_evidence_text: '证据文本为空',
  offset_out_of_range: '字符偏移越界',
  offset_length_mismatch: '偏移长度与证据不一致',
  evidence_not_verbatim: '证据与原文不一致（已拦截）',
  paragraph_mismatch: '段落定位不一致',
  invalid_page: '页码非法',
  invalid_confidence: '置信度超出范围',
  null_candidate: '空候选'
}

/** 解析状态文案（只映射后端已有的三态，不新增状态）。 */
const parseStatusLabels: Record<string, string> = {
  pending: '待解析',
  succeeded: '解析成功',
  failed: '解析失败'
}

/** 事实验证状态文案（来自 E.9 既有状态机）。 */
const verificationStatusLabels: Record<string, string> = {
  verified: '已确认',
  needs_review: '待审核',
  rejected: '已拒绝',
  superseded: '已被新版本取代'
}

const evidenceTypeLabels: Record<string, string> = {
  resume_excerpt: '简历原文摘录',
  user_statement: '用户陈述',
  supporting_doc: '证明材料'
}

function parseStatusLabel(value: string): string {
  return parseStatusLabels[value] ?? value
}

function parseStatusTagType(value: string): 'success' | 'danger' | 'info' {
  if (value === 'succeeded') return 'success'
  if (value === 'failed') return 'danger'
  return 'info'
}

function verificationLabel(value: string): string {
  return verificationStatusLabels[value] ?? value
}

function evidenceTypeLabel(value: string): string {
  return evidenceTypeLabels[value] ?? value
}

/**
 * 加载某版本的事实与证据（E.12 / E12-5）。
 *
 * `versionId = null`（解析失败、无版本）时清空并**不发起请求**——
 * 不把"没有版本"伪装成"加载中"或"空成功"。
 */
async function loadVersionClaims(versionId: number | null): Promise<void> {
  claimsVersionId.value = versionId
  versionClaims.value = []
  claimsError.value = null
  if (versionId === null || selected.value === null) {
    return
  }
  claimsLoading.value = true
  try {
    versionClaims.value = await listVersionClaims(selected.value.id, versionId)
  } catch (error) {
    claimsError.value = error instanceof ApiError ? error.toDisplayText() : '该版本的事实关联加载失败'
  } finally {
    claimsLoading.value = false
  }
}

/**
 * 进入匹配页（E12-6 的入口）。
 *
 * <b>刻意不带任何预选参数</b>：匹配需要用户明确选择"职位 + 简历版本"，
 * 把 versionId 通过 URL 带过去就等于替用户做了选择（且会让"匹配用了哪个版本"
 * 变得难以说清）。这里只做导航，选择权留在匹配页。
 */
function goMatching(): void {
  void router.push({ path: '/matches' })
}

function typeLabel(value: string | null | undefined): string {
  if (!value) return '未知类别'
  return claimTypeLabels[value] ?? value
}

function rejectReasonLabel(reason: string): string {
  return rejectReasonLabels[reason] ?? reason
}

function taskStatusText(status: ExtractionTask['status']): string {
  if (status === 'SUCCEEDED') return '抽取完成'
  if (status === 'FAILED') return '抽取失败'
  return '抽取进行中'
}

/** 真实 AI 模型配置状态中文（当前仅 NOT_CONFIGURED → 未配置）。 */
function modelStatusText(value: string): string {
  return value === 'NOT_CONFIGURED' ? '未配置' : value
}

function taskStatusTagType(status: ExtractionTask['status']): 'success' | 'danger' | 'warning' {
  if (status === 'SUCCEEDED') return 'success'
  if (status === 'FAILED') return 'danger'
  return 'warning'
}

function formatTaskTime(value: string | null): string {
  if (!value) return ''
  const date = new Date(value)
  return Number.isNaN(date.getTime()) ? value : date.toLocaleString('zh-CN', { hour12: false })
}

/** 切换查看历史中的某一次任务（只读回放任务不可重试，已由 retryable 控制）。 */
function selectExtractionTask(task: ExtractionTask): void {
  extractionTask.value = task
  extractionError.value = null
  extractionActionNotice.value = null
}

async function loadExtractionTasks(versionId: number): Promise<void> {
  extractionLoading.value = true
  try {
    // 先看历史（含最近一次结果）；没有历史才清空。
    // 异步抽取已完成的结果在 jdbc 模式下会持久化（重启后可回放）；
    // 服务以内存模式运行时仍可能丢失——空列表按"暂无记录、可重新发起"如实呈现。
    const tasks = await listFactExtractionTasks(selected.value!.id, versionId)
    extractionTasks.value = tasks
    extractionTask.value = tasks.length > 0 ? tasks[0] : null
    extractionHistoryUnavailable.value = tasks.length === 0
  } catch (error) {
    extractionError.value = error instanceof ApiError ? error.toDisplayText() : '抽取任务加载失败'
    extractionHistoryUnavailable.value = false
  } finally {
    extractionLoading.value = false
  }
}

/**
 * E.5-D：重新发起抽取前明确提示"可能重新执行"。
 * 已创建的事实不会被覆盖或重复创建（内容去重 + 拒绝/修改状态不复活）。
 */
async function confirmReExtraction(versionId: number): Promise<void> {
  try {
    await ElMessageBox.confirm(
      '重新抽取将重新执行抽取流程。已确认/已拒绝的事实不会被覆盖，内容重复的候选会自动跳过；确定继续？',
      '重新发起抽取',
      { confirmButtonText: '继续抽取', cancelButtonText: '取消', type: 'info' }
    )
  } catch {
    return // 用户取消
  }
  await startExtraction(versionId)
}

async function openExtraction(version: ResumeVersionSummary): Promise<void> {
  if (!selected.value) return
  extractionDialogVisible.value = true
  extractionVersionId.value = version.id
  extractionError.value = null
  extractionActionNotice.value = null
  extractionTask.value = null
  extractionTasks.value = []
  await loadExtractionTasks(version.id)
}

/** 一次用户动作一个幂等键；同一次提交的重试复用同一个键。 */
function newIdempotencyKey(): string {
  const cryptoApi = globalThis.crypto
  if (cryptoApi && typeof cryptoApi.randomUUID === 'function') {
    return cryptoApi.randomUUID()
  }
  return `ui-${Date.now().toString(36)}-${Math.random().toString(36).slice(2, 10)}`
}

function delay(ms: number): Promise<void> {
  return new Promise((resolve) => setTimeout(resolve, ms))
}

const AI_TASK_STATUS_TEXT: Record<string, string> = {
  queued: '排队中',
  running: '执行中',
  completed: '已完成',
  completed_with_errors: '部分完成',
  failed: '失败',
  interrupted: '已中止'
}

/** 轮询异步任务到终态，再回读既有抽取任务以展示完整明细。 */
async function pollExtractionTask(
  resumeId: number,
  versionId: number,
  taskId: number
): Promise<void> {
  const deadline = Date.now() + 90_000
  let last: AiTaskView | null = null
  while (Date.now() < deadline) {
    last = await getAiTask(taskId)
    if (['completed', 'completed_with_errors', 'failed', 'interrupted'].includes(last.status)) {
      break
    }
    extractionActionNotice.value = {
      type: 'info',
      text: `异步任务 #${taskId} ${AI_TASK_STATUS_TEXT[last.status] ?? last.status}`
        + `（重试 ${last.retryCount}/${last.maxRetries}）`
    }
    await delay(1500)
  }
  if (!last) {
    throw new Error('异步任务查询失败')
  }
  if (!['completed', 'completed_with_errors', 'failed', 'interrupted'].includes(last.status)) {
    extractionActionNotice.value = {
      type: 'warning',
      text: `异步任务 #${taskId} 仍在执行，请稍后刷新查看结果`
    }
    return
  }
  // result_json 已含完整摘要；这里仍回读 latest，拿合并内存与历史后的最新任务视图
  for (let attempt = 0; attempt < 6; attempt++) {
    try {
      extractionTask.value = await getLatestFactExtraction(resumeId, versionId)
      break
    } catch {
      await delay(500)
    }
  }
  // 同步刷新历史列表（新任务可能尚未出现在打开对话框时的列表里）
  if (extractionTask.value) {
    const index = extractionTasks.value.findIndex(
      (item) => item.taskId === extractionTask.value!.taskId)
    if (index >= 0) {
      extractionTasks.value[index] = extractionTask.value
    } else {
      extractionTasks.value.unshift(extractionTask.value)
    }
  }
  if (last.status === 'completed' || last.status === 'completed_with_errors') {
    extractionActionNotice.value = {
      type: 'success',
      text: `异步任务 #${taskId} 已完成，已刷新抽取结果`
    }
  } else {
    extractionActionNotice.value = {
      type: 'error',
      text: `异步任务 #${taskId} ${AI_TASK_STATUS_TEXT[last.status] ?? last.status}`
        + `：${last.errorCode ?? '未知错误'}`
    }
  }
}

async function startExtraction(versionId: number): Promise<void> {
  if (!selected.value || extractionLoading.value) return
  extractionLoading.value = true
  extractionError.value = null
  extractionActionNotice.value = null
  try {
    const task = await startFactExtractionAsync(
      selected.value.id, versionId, newIdempotencyKey())
    extractionActionNotice.value = {
      type: 'info',
      text: `异步任务 #${task.taskId} 已入队，正在执行…`
    }
    await pollExtractionTask(selected.value.id, versionId, task.taskId)
  } catch (error) {
    extractionError.value = error instanceof ApiError ? error.toDisplayText() : '抽取启动失败'
  } finally {
    extractionLoading.value = false
  }
}

async function retryExtraction(versionId: number): Promise<void> {
  if (!extractionTask.value || extractionLoading.value) return
  extractionLoading.value = true
  extractionError.value = null
  try {
    const task = await retryFactExtraction(extractionTask.value.taskId)
    extractionTask.value = task
    const index = extractionTasks.value.findIndex((item) => item.taskId === task.taskId)
    if (index >= 0) {
      extractionTasks.value[index] = task
    }
  } catch (error) {
    extractionError.value = error instanceof ApiError ? error.toDisplayText() : '重试失败'
    if (error instanceof ApiError && error.code === 42205 && selected.value) {
      // 重试次数耗尽：刷新历史如实显示
      await loadExtractionTasks(versionId)
    }
  } finally {
    extractionLoading.value = false
  }
}

/** 逐条审核：确认进入事实库（参与匹配）；拒绝永不创建证据。 */
async function reviewCreatedFact(claimId: string, action: 'confirm' | 'reject'): Promise<void> {
  if (reviewingClaimId.value) return
  reviewingClaimId.value = claimId
  extractionActionNotice.value = null
  try {
    const detail = action === 'confirm' ? await confirmClaim(claimId) : await rejectClaim(claimId)
    const status = detail.claim.verificationStatus
    if (extractionTask.value?.summary) {
      const fact = extractionTask.value.summary.created.find(item => item.claimId === claimId)
      if (fact) fact.verificationStatus = status
    }
    extractionActionNotice.value = {
      type: 'success',
      text: action === 'confirm'
        ? '已确认：该事实进入事实库（verified）'
        : '已拒绝：该事实不会生成证据、不会参与匹配'
    }
  } catch (error) {
    extractionActionNotice.value = {
      type: 'error',
      text: error instanceof ApiError ? error.toDisplayText() : '审核操作失败'
    }
  } finally {
    reviewingClaimId.value = null
  }
}

onMounted(async () => {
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
    // E.12：深链 /resumes/:resumeId 直接打开对应简历
    const routeResumeId = parseRouteResumeId()
    if (routeResumeId !== null) {
      await openResume(routeResumeId)
    }
  } catch (error) {
    pageState.value = error instanceof ApiError && error.httpStatus === 503 ? 'unavailable' : 'error'
    pageError.value = error instanceof ApiError ? error.toDisplayText() : '身份加载失败'
  }
})

/** 路由参数里的简历 id（非法值返回 null，不猜、不吞掉成 0）。 */
function parseRouteResumeId(): number | null {
  const raw = route.params.resumeId
  const value = Array.isArray(raw) ? raw[0] : raw
  const parsed = Number(value)
  return Number.isInteger(parsed) && parsed > 0 ? parsed : null
}

// 地址栏变化（前进/后退/直接改 URL）时同步详情，避免页面与 URL 不一致
watch(
  () => route.params.resumeId,
  async () => {
    if (pageState.value !== 'ready') {
      return
    }
    const resumeId = parseRouteResumeId()
    if (resumeId === null || selected.value?.id === resumeId) {
      return
    }
    await openResume(resumeId)
  }
)

async function loadList(): Promise<void> {
  listLoading.value = true
  try {
    resumes.value = await listResumes()
  } catch (error) {
    uploadNotice.value = {
      type: 'error',
      text: error instanceof ApiError ? error.toDisplayText() : '简历列表加载失败'
    }
  } finally {
    listLoading.value = false
  }
}

function onFileChange(file: { raw?: File }): void {
  uploadFile.value = file.raw ?? null
  uploadNotice.value = null
}

async function submitUpload(): Promise<void> {
  if (!uploadFile.value || uploading.value) {
    return
  }
  uploading.value = true
  uploadNotice.value = null
  try {
    const detail = await uploadResume(uploadFile.value, uploadTitle.value)
    // 以服务器返回为准：解析失败也走这里，但 parseStatus=failed
    uploadNotice.value = detail.parseStatus === 'succeeded'
      ? { type: 'success', text: '上传并解析成功' }
      : { type: 'warning', text: '已上传，但文本解析失败（原件已保存）' }
    uploadFile.value = null
    uploadTitle.value = ''
    await loadList()
    await openResume(detail.id)
  } catch (error) {
    // 失败保留用户已选文件与标题
    const display = error instanceof ApiError ? error.toDisplayText() : '上传失败'
    const type = error instanceof ApiError && error.httpStatus === 503 ? 'warning' : 'error'
    uploadNotice.value = { type, text: `上传失败：${display}` }
  } finally {
    uploading.value = false
  }
}

async function openResume(resumeId: number): Promise<void> {
  detailLoading.value = true
  detailError.value = null
  saveNotice.value = null
  try {
    const [detail, versionList] = await Promise.all([getResume(resumeId), listVersions(resumeId)])
    selected.value = detail
    versions.value = versionList
    editorVersion.value = detail.currentVersion
    editorContent.value = detail.currentVersion?.content ?? ''
    // E.12：详情可深链（/resumes/:resumeId）；地址与当前选中保持一致，刷新后仍能回到这里
    if (String(resumeId) !== String(route.params.resumeId ?? '')) {
      void router.replace({ name: 'resume-detail', params: { resumeId: String(resumeId) } })
    }
    await loadVersionClaims(detail.currentVersion?.id ?? null)
  } catch (error) {
    selected.value = null
    versions.value = []
    versionClaims.value = []
    claimsVersionId.value = null
    detailError.value = error instanceof ApiError ? error.toDisplayText() : '简历详情加载失败'
  } finally {
    detailLoading.value = false
  }
}

/** 打开某版本文本与证据。只依赖 id：列表行与"当前版本"对象都能直接传入。 */
async function openVersion(version: { id: number }): Promise<void> {
  if (!selected.value) {
    return
  }
  detailError.value = null
  try {
    const full = await getVersion(selected.value.id, version.id)
    editorVersion.value = full
    editorContent.value = full.content
    saveNotice.value = null
    await loadVersionClaims(full.id)
  } catch (error) {
    detailError.value = error instanceof ApiError ? error.toDisplayText() : '版本加载失败'
  }
}

async function saveEditedContent(): Promise<void> {
  if (!selected.value || !editorVersion.value || saving.value) {
    return
  }
  if (editorContent.value.trim().length === 0) {
    saveNotice.value = { type: 'warning', text: '内容不能为空' }
    return
  }
  saving.value = true
  saveNotice.value = null
  try {
    const created = await updateVersionContent(
      selected.value.id,
      editorVersion.value.id,
      editorContent.value
    )
    // 成功：服务端返回新版本，页面据此更新（不是本地状态当成功）
    editorVersion.value = created
    editorContent.value = created.content
    saveNotice.value = { type: 'success', text: `已保存为版本 ${created.versionNo}（user_edit）` }
    await Promise.all([loadList(), refreshDetail()])
  } catch (error) {
    const display = error instanceof ApiError ? error.toDisplayText() : '保存失败'
    const type = error instanceof ApiError && error.httpStatus === 503 ? 'warning' : 'error'
    // 保留用户输入
    saveNotice.value = { type, text: `保存失败，已保留您的编辑内容：${display}` }
  } finally {
    saving.value = false
  }
}

async function refreshDetail(): Promise<void> {
  if (!selected.value) {
    return
  }
  try {
    const [detail, versionList] = await Promise.all([
      getResume(selected.value.id),
      listVersions(selected.value.id)
    ])
    selected.value = detail
    versions.value = versionList
  } catch {
    // 刷新失败不覆盖当前展示（用户内容仍在编辑区）
  }
}

const sourceLabel = (source: string): string =>
  source === 'parse' ? '解析' : source === 'user_edit' ? '人工修改' : source

/** ISO 时间转可读形式（仅截断显示，不做时区换算——服务端给的是 UTC，页面标注 UTC）。 */
function formatTime(value: string | null): string {
  if (!value) {
    return '—'
  }
  return value.replace('T', ' ').replace('Z', '').slice(0, 19)
}
</script>

<template>
  <section class="page">
    <header class="page-head">
      <h1 class="page-title">简历管理</h1>
      <p class="page-sub">
        上传 PDF/DOCX/TXT，后端保存原件并调用 AI 服务解析文本；修改解析结果会生成新版本（历史版本永不覆盖）。
      </p>
    </header>

    <el-card v-if="pageState === 'loading'" shadow="never" class="page-card">
      <el-skeleton :rows="3" animated />
    </el-card>

    <el-alert v-else-if="pageState === 'unauthenticated'" type="info" :closable="false" show-icon
      title="尚未登录" description="简历属于个人敏感数据，需要登录后访问。">
      <el-button type="primary" size="small" class="mt8"
        @click="router.push({ name: 'login', query: { redirect: '/resumes' } })">去登录</el-button>
    </el-alert>

    <el-alert v-else-if="pageState === 'unavailable'" type="warning" :closable="false" show-icon
      title="认证服务暂时不可用" :description="pageError ?? undefined" />

    <el-alert v-else-if="pageState === 'error'" type="error" :closable="false" show-icon
      title="加载失败" :description="pageError ?? undefined" />

    <template v-else>
      <!-- 上传 -->
      <el-card shadow="never" class="page-card">
        <template #header>上传简历（PDF / DOCX / TXT，≤ 10 MB）</template>
        <div class="upload-row">
          <input type="file" accept=".pdf,.docx,.txt"
            @change="(e) => onFileChange({ raw: (e.target as HTMLInputElement).files?.[0] })" />
          <el-input v-model="uploadTitle" placeholder="标题（可选，默认取文件名）" class="title-input" />
          <el-button type="primary" :loading="uploading" :disabled="!uploadFile || uploading"
            @click="submitUpload">{{ uploading ? '处理中…' : '上传并解析' }}</el-button>
        </div>
        <p class="hint">
          说明：文件内容会经过格式校验（扩展名 + 文件结构），原件保存在服务端存储根目录；
          解析由内部 AI 服务完成，不发送到任何外部服务。TXT 需为 UTF-8 文本。
        </p>
        <el-alert v-if="uploadNotice" class="mt8" :type="uploadNotice.type" :closable="false"
          show-icon :title="uploadNotice.text" />
      </el-card>

      <!-- 列表 -->
      <el-card shadow="never" class="page-card" v-loading="listLoading">
        <template #header>
          <div class="card-head">
            <span>我的简历（{{ resumes.length }}）</span>
            <el-button size="small" plain @click="loadList">刷新</el-button>
          </div>
        </template>
        <el-empty v-if="resumes.length === 0" description="还没有简历，先上传一份 PDF、DOCX 或 TXT" />
        <el-table v-else :data="resumes" size="small" border
          @row-click="(row: ResumeSummary) => openResume(row.id)">
          <el-table-column prop="title" label="标题" min-width="150" />
          <el-table-column prop="fileType" label="类型" width="76" />
          <el-table-column label="当前版本" width="96">
            <template #default="{ row }">
              <span v-if="row.latestVersionNo !== null">v{{ row.latestVersionNo }}</span>
              <el-tag v-else size="small" type="info">无版本</el-tag>
            </template>
          </el-table-column>
          <el-table-column prop="versionCount" label="版本数" width="80" />
          <el-table-column label="解析状态" width="110">
            <template #default="{ row }">
              <el-tag size="small" :type="parseStatusTagType(row.parseStatus)">
                {{ parseStatusLabel(row.parseStatus) }}
              </el-tag>
            </template>
          </el-table-column>
          <el-table-column label="最近版本时间（UTC）" width="180">
            <template #default="{ row }">
              <span :class="{ muted: !row.lastVersionAt }">{{ formatTime(row.lastVersionAt) }}</span>
            </template>
          </el-table-column>
          <el-table-column label="上传时间（UTC）" width="180">
            <template #default="{ row }">{{ formatTime(row.createdAt) }}</template>
          </el-table-column>
          <el-table-column label="操作" width="120">
            <template #default="{ row }">
              <el-button size="small" link type="primary" @click.stop="openResume(row.id)">详情</el-button>
              <el-button size="small" link type="primary" @click.stop="openResume(row.id)">版本</el-button>
            </template>
          </el-table-column>
        </el-table>
        <p class="hint">
          说明：列表中的"版本数 / 当前版本 / 最近版本时间"均为服务端聚合结果。
          <b>本模型没有 updated_at 字段</b>，因此这里展示的是"最近一次版本创建时间"，
          不叫"更新时间"——两者的区别是有意保留的。
        </p>
      </el-card>

      <!-- 详情 -->
      <el-card v-if="selected" shadow="never" class="page-card" v-loading="detailLoading">
        <template #header>
          <div class="card-head">
            <span>
              {{ selected.title }}
              <el-tag size="small" :type="parseStatusTagType(selected.parseStatus)">
                {{ parseStatusLabel(selected.parseStatus) }}
              </el-tag>
              <el-tag size="small" type="info">版本 {{ selected.versionCount }}</el-tag>
            </span>
            <div class="card-head-actions">
              <el-button size="small" type="primary" plain @click="router.push('/claims')">
                管理事实
              </el-button>
              <el-button size="small" plain @click="openResume(selected.id)">重新加载</el-button>
            </div>
          </div>
        </template>

        <el-alert v-if="detailError" type="error" :closable="false" show-icon :title="detailError" />

        <template v-if="selected.currentVersion || editorContent">
          <p class="hint">
            当前编辑基线：版本 {{ editorVersion?.versionNo ?? '—' }}（{{ sourceLabel(editorVersion?.source ?? '') }}）。
            保存会生成<b>新版本</b>（user_edit），历史版本（含原始解析结果）永久保留。
            单次编辑上限 200000 字符（与后端一致）。
          </p>
          <el-input v-model="editorContent" type="textarea" :rows="14" maxlength="200000"
            show-word-limit placeholder="解析文本" />
          <div class="actions">
            <el-button type="primary" :loading="saving" @click="saveEditedContent">
              {{ saving ? '保存中…' : '保存为新版本' }}
            </el-button>
            <el-button :disabled="saving || !selected.currentVersion"
              @click="selected.currentVersion && openVersion({ ...selected.currentVersion })">
              还原为当前版本
            </el-button>
          </div>
          <el-alert v-if="saveNotice" class="mt8" :type="saveNotice.type" :closable="false"
            show-icon :title="saveNotice.text" />
        </template>

        <el-alert v-else type="warning" :closable="false" show-icon title="解析失败，暂无文本"
          description="原件已保存。解析失败可能是文件损坏、编码不是 UTF-8，或无可提取文本。" />

        <el-divider content-position="left">版本历史（只读，永不覆盖）</el-divider>
        <el-table :data="versions" size="small" border>
          <el-table-column prop="versionNo" label="版本" width="66" />
          <el-table-column label="来源" width="100">
            <template #default="{ row }">
              <el-tag size="small" :type="row.source === 'parse' ? 'info' : 'success'">
                {{ sourceLabel(row.source) }}
              </el-tag>
            </template>
          </el-table-column>
          <el-table-column prop="fileType" label="类型" width="70" />
          <el-table-column label="当前版本" width="90">
            <template #default="{ row }">
              <el-tag v-if="row.current" size="small" type="success">当前</el-tag>
              <span v-else class="muted">历史</span>
            </template>
          </el-table-column>
          <el-table-column label="事实 / 证据" width="110">
            <template #default="{ row }">
              {{ row.claimCount }} 条 / {{ row.evidenceCount }} 条
            </template>
          </el-table-column>
          <el-table-column label="创建时间（UTC）" width="170">
            <template #default="{ row }">{{ formatTime(row.createdAt) }}</template>
          </el-table-column>
          <el-table-column label="操作" width="300">
            <template #default="{ row }">
              <el-button size="small" link type="primary" @click="openVersion(row)">查看正文</el-button>
              <!-- E.5-B：跳到事实库并按该版本过滤（该版本支撑了哪些事实） -->
              <el-button
                size="small"
                link
                type="primary"
                @click="router.push({ path: '/claims', query: { resumeVersionId: String(row.id) } })"
              >
                关联事实
              </el-button>
              <!-- E.5-C：抽取事实（候选创建 → 人工审核 → 进入事实库） -->
              <el-button size="small" link type="primary" @click="openExtraction(row)">
                抽取事实
              </el-button>
              <!-- E12-6：只做导航，匹配页仍需用户自己选职位与版本 -->
              <el-button size="small" link type="primary" @click="goMatching()">
                去匹配
              </el-button>
            </template>
          </el-table-column>
        </el-table>

        <!-- E.12 / E12-5：当前查看版本的事实与证据（只读，真实数据） -->
        <el-divider content-position="left">
          该版本的事实与证据
          <span v-if="claimsVersionId !== null" class="muted">（版本 {{ claimsVersionId }}）</span>
        </el-divider>
        <el-alert v-if="claimsError" type="error" :closable="false" show-icon :title="claimsError" />
        <div v-else v-loading="claimsLoading">
          <el-empty v-if="!claimsLoading && versionClaims.length === 0"
            description="该版本还没有被任何事实引用（尚未抽取，或候选尚未确认）" />
          <div v-for="claim in versionClaims" :key="claim.claimId" class="claim-item">
            <div class="claim-head">
              <el-tag size="small">{{ typeLabel(claim.claimType) }}</el-tag>
              <el-tag size="small"
                :type="claim.verificationStatus === 'verified' ? 'success' : claim.verificationStatus === 'rejected' ? 'danger' : 'warning'">
                {{ verificationLabel(claim.verificationStatus) }}
              </el-tag>
              <el-tag v-if="claim.pendingIdentity" size="small" type="warning">
                身份待定（不参与匹配与生成）
              </el-tag>
              <span class="spacer" />
              <span class="muted">版本 v{{ claim.versionNo }}</span>
            </div>
            <p class="claim-text">{{ claim.claimText }}</p>
            <div v-for="item in claim.evidence" :key="item.evidenceId" class="evidence-row">
              <el-tag size="small" type="info">{{ evidenceTypeLabel(item.evidenceType) }}</el-tag>
              <span class="evidence-text">「{{ item.evidenceText }}」</span>
              <span v-if="item.locator" class="evidence-loc">
                段落
                <template v-if="item.locator.paragraph !== null">{{ item.locator.paragraph }}</template>
                <template v-else>未标注（允许）</template>
                ，字符 {{ item.locator.charStart }}–{{ item.locator.charEnd }}
                <template v-if="item.locator.page !== null">，第 {{ item.locator.page }} 页</template>
                <template v-else>，页码未标注</template>
              </span>
              <span class="muted">证据 {{ item.evidenceId }}</span>
              <span v-if="item.resumeVersionId !== null" class="muted">
                锚定版本 {{ item.resumeVersionId }}
              </span>
            </div>
            <p v-if="!claim.evidence.length" class="hint">该事实在本版本上没有当前有效证据</p>
          </div>
        </div>
        <p class="hint">
          说明：证据只展示被引用的片段与定位（段落 1-based、可空；字符区间恒定有效）。
          "段落未标注"是合法状态而不是证据无效；这里也不会把"解析成功"当成"事实已验证"——
          事实的验证状态只由人工确认改变。
        </p>
      </el-card>
    </template>

    <!-- E.5-C：事实抽取对话框 -->
    <el-dialog v-model="extractionDialogVisible" title="简历事实抽取" width="760px" top="6vh">
      <div v-loading="extractionLoading">
        <el-alert v-if="extractionError" class="mb8" type="error" :closable="false" show-icon
          :title="extractionError" />
        <el-alert v-if="extractionActionNotice" class="mb8" :type="extractionActionNotice.type"
          :closable="false" show-icon :title="extractionActionNotice.text" />

        <template v-if="extractionTask">
          <div class="extract-status-row">
            <el-tag size="small" :type="taskStatusTagType(extractionTask.status)">
              {{ taskStatusText(extractionTask.status) }}
            </el-tag>
            <span class="extract-meta">任务 {{ extractionTask.taskId }}</span>
            <span v-if="extractionTask.status === 'FAILED'" class="extract-meta extract-fail">
              {{ extractionTask.failureReason ? failureReasonText(extractionTask.failureReason) : '' }}
              <template v-if="extractionTask.retryable !== false">
                （失败重试 {{ extractionTask.retryCount }}/{{ extractionTask.maxFailedRetries }} 次）
              </template>
              <template v-else>
                （服务端已重试 {{ extractionTask.retryCount }} 次；历史记录不可在此重试）
              </template>
            </span>
            <span class="spacer" />
            <el-button
              v-if="extractionTask.status === 'FAILED' && extractionTask.retryable !== false"
              size="small" type="warning" plain
              :disabled="extractionTask.retryCount >= extractionTask.maxFailedRetries"
              @click="extractionVersionId !== null && retryExtraction(extractionVersionId)">
              重试
            </el-button>
            <el-button v-if="extractionVersionId !== null" size="small" type="primary" plain
              :disabled="extractionTask.status === 'RUNNING' && extractionTask.retryable !== false"
              @click="confirmReExtraction(extractionVersionId)">
              重新抽取
            </el-button>
          </div>

          <el-collapse v-if="extractionTasks.length > 1" class="mb8">
            <el-collapse-item
              :title="`历史任务（${extractionTasks.length} 条，点击切换查看）`"
              name="history">
              <div class="extract-history">
                <button
                  v-for="task in extractionTasks"
                  :key="task.taskId"
                  type="button"
                  class="history-item"
                  :class="{ active: extractionTask?.taskId === task.taskId }"
                  @click="selectExtractionTask(task)">
                  <el-tag size="small" :type="taskStatusTagType(task.status)">
                    {{ taskStatusText(task.status) }}
                  </el-tag>
                  <span class="history-time">{{ formatTaskTime(task.createdAt) }}</span>
                  <span class="history-meta">任务 {{ task.taskId }}</span>
                  <span v-if="task.summary" class="history-meta">
                    候选 {{ task.summary.candidateCount }} · 新建 {{ task.summary.createdCount }}
                    · 无证据 {{ task.summary.rejected.length }}
                  </span>
                  <span v-else-if="task.status === 'FAILED'" class="history-meta history-fail">
                    {{ task.failureReason ? failureReasonText(task.failureReason) : '抽取失败' }}
                  </span>
                  <span v-else class="history-meta">执行中</span>
                </button>
              </div>
            </el-collapse-item>
          </el-collapse>

          <el-alert v-if="extractionTask.summary" class="mb8" type="info" :closable="false" show-icon
            :title="`规则基线抽取（${extractionTask.summary.extractorVersion}，非大模型）· 真实 AI 模型：${modelStatusText(extractionTask.summary.modelStatus)}`"
            :description="'候选 ' + extractionTask.summary.candidateCount + ' 条：新建待审核事实 ' + extractionTask.summary.createdCount + ' 条，跳过重复 ' + (extractionTask.summary.duplicateSkippedCount + extractionTask.summary.batchDuplicateCount) + ' 条，无可靠原文证据 ' + extractionTask.summary.rejected.length + ' 条。'" />

          <template v-if="extractionTask.summary">
            <el-divider content-position="left">候选事实（逐条审核）</el-divider>
            <el-empty v-if="extractionTask.summary.created.length === 0"
              description="本版本没有可定位的候选事实" />
            <div v-for="fact in extractionTask.summary.created" :key="fact.claimId" class="fact-item">
              <div class="fact-head">
                <el-tag size="small">{{ typeLabel(fact.claimType) }}</el-tag>
                <el-tag size="small"
                  :type="fact.verificationStatus === 'verified' ? 'success' : fact.verificationStatus === 'rejected' ? 'danger' : 'warning'">
                  {{ fact.verificationStatus === 'verified' ? '已确认' : fact.verificationStatus === 'rejected' ? '已拒绝' : '待审核' }}
                </el-tag>
                <span class="spacer" />
                <el-button size="small" type="success" plain
                  :disabled="fact.verificationStatus !== 'needs_review' || reviewingClaimId !== null"
                  :loading="reviewingClaimId === fact.claimId"
                  @click="reviewCreatedFact(fact.claimId, 'confirm')">
                  确认
                </el-button>
                <el-button size="small" type="danger" plain
                  :disabled="fact.verificationStatus !== 'needs_review' || reviewingClaimId !== null"
                  @click="reviewCreatedFact(fact.claimId, 'reject')">
                  拒绝
                </el-button>
              </div>
              <p class="fact-text">{{ fact.claimText }}</p>
              <div class="fact-evidence">
                <span class="fact-evidence-label">原文摘录</span>
                <span class="fact-evidence-text">「{{ fact.evidenceText }}」</span>
                <span v-if="fact.locator" class="fact-evidence-loc">
                  段落 {{ fact.locator.paragraph }}，字符 {{ fact.locator.charStart }}–{{ fact.locator.charEnd }}
                  <template v-if="fact.locator.page !== null">，第 {{ fact.locator.page }} 页</template>
                </span>
              </div>
            </div>

            <template v-if="extractionTask.summary.rejected.length > 0">
              <el-divider content-position="left">无可靠原文证据（未入库、不参与匹配）</el-divider>
              <div v-for="(item, index) in extractionTask.summary.rejected"
                :key="'rejected-' + index" class="fact-item rejected">
                <div class="fact-head">
                  <el-tag size="small" type="danger">{{ rejectReasonLabel(item.reason) }}</el-tag>
                  <el-tag v-if="item.category" size="small" type="info">{{ typeLabel(item.category) }}</el-tag>
                </div>
                <p v-if="item.factText" class="fact-text">{{ item.factText }}</p>
              </div>
            </template>
          </template>

          <el-alert v-else-if="extractionTask.status === 'FAILED'" class="mb8" type="warning"
            :closable="false" show-icon title="本次抽取没有产生任何事实（事务已回滚，无半成品）"
            :description="extractionTask.failureReason ? failureReasonText(extractionTask.failureReason) : undefined" />
        </template>

        <el-empty v-else-if="!extractionLoading"
          description="该版本还没有抽取任务" />
        <el-alert v-if="extractionHistoryUnavailable && !extractionTask && !extractionLoading"
          class="mb8" type="info" :closable="false" show-icon
          title="暂无任务记录"
          description="任务历史来自已落库的异步抽取结果（jdbc 模式重启后仍可回放；内存模式可能丢失）。你可以随时重新发起抽取；已创建的事实不会丢失。" />
        <div v-if="extractionVersionId !== null && !extractionTask" class="actions">
          <el-button type="primary" :loading="extractionLoading"
            @click="startExtraction(extractionVersionId)">开始抽取</el-button>
        </div>
        <p class="hint">
          事实由规则自动抽取，只有你逐条确认后才会参与匹配；AI 不会自行确认，被拒候选也不会创建事实。
        </p>
      </div>
    </el-dialog>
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

.card-head-actions {
  display: flex;
  gap: 8px;
  align-items: center;
}

.upload-row {
  display: flex;
  gap: 8px;
  align-items: center;
  flex-wrap: wrap;
}

.title-input {
  max-width: 260px;
}

.hint {
  margin: 8px 0 0;
  font-size: 12px;
  color: var(--el-text-color-secondary);
  line-height: 1.7;
}

.actions {
  display: flex;
  gap: 8px;
  margin-top: 12px;
}

.mt8 {
  margin-top: 8px;
}

.mb8 {
  margin-bottom: 8px;
}

.extract-status-row {
  display: flex;
  align-items: center;
  gap: 8px;
  margin-bottom: 8px;
}

.extract-meta {
  font-size: 12px;
  color: var(--el-text-color-secondary);
}

.extract-fail {
  color: var(--el-color-danger);
}

.extract-history {
  display: flex;
  flex-direction: column;
  gap: 6px;
}

.history-item {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: 8px;
  width: 100%;
  padding: 8px 10px;
  border: 1px solid var(--el-border-color-lighter);
  border-radius: 6px;
  background: transparent;
  color: inherit;
  font: inherit;
  text-align: left;
  cursor: pointer;
}

.history-item:hover {
  background: var(--el-fill-color-light);
}

.history-item.active {
  border-color: var(--el-color-primary);
  background: var(--el-color-primary-light-9);
}

.history-time {
  font-size: 12px;
  color: var(--el-text-color-secondary);
  font-variant-numeric: tabular-nums;
}

.history-meta {
  font-size: 12px;
  color: var(--el-text-color-secondary);
}

.history-fail {
  color: var(--el-color-danger);
}

.spacer {
  flex: 1;
}

.fact-item {
  border: 1px solid var(--el-border-color-lighter);
  border-radius: 6px;
  padding: 10px 12px;
  margin-bottom: 10px;
}

.fact-item.rejected {
  background: var(--el-fill-color-light);
}

.fact-head {
  display: flex;
  align-items: center;
  gap: 8px;
}

.fact-text {
  margin: 6px 0;
  font-size: 14px;
  line-height: 1.6;
}

.fact-evidence {
  font-size: 12px;
  color: var(--el-text-color-secondary);
  line-height: 1.7;
}

.fact-evidence-label {
  margin-right: 6px;
  color: var(--el-text-color-secondary);
}

.fact-evidence-text {
  color: var(--el-text-color-regular);
}

.fact-evidence-loc {
  margin-left: 8px;
}

/* E.12：版本证据面板 */
.muted {
  color: var(--el-text-color-secondary);
  font-size: 12px;
}

.claim-item {
  border: 1px solid var(--el-border-color-lighter);
  border-radius: 6px;
  padding: 10px 12px;
  margin-bottom: 10px;
}

.claim-head {
  display: flex;
  align-items: center;
  gap: 8px;
}

.claim-text {
  margin: 6px 0;
  font-size: 14px;
  line-height: 1.6;
}

.evidence-row {
  display: flex;
  flex-wrap: wrap;
  align-items: baseline;
  gap: 8px;
  padding: 4px 0;
  border-top: 1px dashed var(--el-border-color-lighter);
  font-size: 12px;
}

.evidence-text {
  color: var(--el-text-color-regular);
}

.evidence-loc {
  color: var(--el-text-color-secondary);
}
</style>
