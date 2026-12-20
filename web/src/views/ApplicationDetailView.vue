<script setup lang="ts">
import { computed, onMounted, ref } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { ElMessage, ElMessageBox } from 'element-plus'

import { ApiError } from '../api/errors'
import { getAccessToken, refreshSession } from '../api/auth'
import { useAuthStore } from '../stores/auth'
import {
  causeLabels,
  completionSourceText,
  editApplicationContent,
  exportApplicationVersion,
  generateMaterial,
  getApplication,
  getApplicationVersion,
  getApplicationTimeline,
  getInterviewPrep,
  getVersionTrace,
  getVersionDiff,
  isVersionLimitError,
  kindLabels,
  listApplicationVersions,
  listCurrentVersions,
  listGenerationRefs,
  reportApplicationProgress,
  statusLabels,
  timelineSourceTagType,
  traceLocatorText,
  traceParagraphText,
  type ApplicationDetail,
  type ApplicationVersionView,
  type CurrentVersionPointer,
  type GenerationRefView,
  type InterviewPrep,
  type MaterialTrace,
  type TimelineEvent,
  type VersionDiff
} from '../api/applications'
import { approvalStatusLabels, listApprovals, type ApprovalView } from '../api/approvals'
import {
  getEvidenceLocation,
  locationFailureText,
  type EvidenceLocation
} from '../api/claims'
import { listJobs, type JobSummary } from '../api/jobs'
import { listMatches, type MatchSummary } from '../api/matches'
import ApprovalPanel from '../components/ApprovalPanel.vue'
import VerificationPanel from '../components/VerificationPanel.vue'
import { useIsNarrow } from '../composables/useIsNarrow'
import { formatDateTime } from '../utils/datetime'

/**
 * 申请详情（E.6-A；E.10-C / N-6 增加材料版本审查；E.15 增加材料工作区）。
 *
 * 真实链路：详情/版本/引用/审批状态/当前版本指针/引用追溯全部来自 API；
 * 编辑 = 追加新版本（服务端为准），编辑失败保留输入；历史版本只读；
 * 引用为版本保存时定格的快照。
 * E15-4：当前版本只认服务端 current-versions 指针，前端不按最大 versionNo 推断。
 * E15-6：版本引用追溯合并事实原文/验证状态/来源类型/证据定位，历史版本读自己的快照；
 *        定位上下文按需调用 E.13 证据定位接口，失败展示服务端真实原因。
 * 诚实边界：材料版本/引用的持久性以服务端 `persistenceMode` 为准
 * （memory 重启丢失；jdbc 已落库保留），不在页面写死某一种模式。
 * 审批边界：本页只提供"批准当前版本"入口（旧版本只读）；批准不等于投递，本系统无投递能力。
 */
const auth = useAuthStore()
const route = useRoute()
const router = useRouter()

type PageState = 'loading' | 'ready' | 'unauthenticated' | 'error' | 'notfound'
const pageState = ref<PageState>('loading')
const pageError = ref<string | null>(null)

const detail = ref<ApplicationDetail | null>(null)

/** 服务端当前存储模式：jdbc 时版本/引用/审批已落库，内存警示不再适用。 */
const persistentStorage = computed(() => detail.value?.persistenceMode === 'jdbc')
/** 窄屏（≤768px）时 el-descriptions 降为单列，避免标签被挤成竖排。 */
const isNarrow = useIsNarrow()
const versions = ref<ApplicationVersionView[]>([])
const refs = ref<GenerationRefView[]>([])
const refsLoading = ref(false)
const jobs = ref<JobSummary[]>([])
/** 当前职位的最新匹配记录（JD 优化的命中信息源；无匹配时为 null）。 */
const latestMatch = ref<MatchSummary | null>(null)

const editing = ref(false)
const editKind = ref('resume')
const editText = ref('')
const editNotice = ref<{ type: 'success' | 'error' | 'warning'; text: string } | null>(null)
const generating = ref(false)
/** 导出进行中（'docx' | 'pdf' | null）。 */
const exporting = ref<'docx' | 'pdf' | null>(null)
const exportNotice = ref<{ type: 'success' | 'error'; text: string } | null>(null)
/** 面试准备弹窗状态（P1-4，只读）。 */
const prepVisible = ref(false)
const prepLoading = ref(false)
const prepError = ref<string | null>(null)
const prep = ref<InterviewPrep | null>(null)
const genNotice = ref<{ type: 'success' | 'error' | 'warning'; text: string } | null>(null)
/** HR 最新消息（不可信输入，仅 reply 使用；不回显、不自动发送）。 */
const hrMessage = ref('')

/** 逐版本审批状态（由后端审批列表推导，不本地臆断）。 */
const approvals = ref<ApprovalView[]>([])
const approvalsError = ref<string | null>(null)

/** 版本审查抽屉。 */
const versionDialogVisible = ref(false)
const selectedVersion = ref<ApplicationVersionView | null>(null)
const selectedRefs = ref<GenerationRefView[]>([])
const versionLoading = ref(false)
const versionError = ref<string | null>(null)

/** E15-4：服务端当前版本指针（前端不按最大 versionNo 推断）。 */
const currentPointers = ref<CurrentVersionPointer[]>([])
const pointerError = ref<string | null>(null)

/** E15-6：版本引用追溯 + 按需加载的 E.13 证据定位上下文。 */
const versionTrace = ref<MaterialTrace | null>(null)
const traceLoading = ref(false)
const traceError = ref<string | null>(null)

/** E.20-A：该版本与上一版的差异（只读；批准前核对 content_hash 变化用）。 */
const versionDiff = ref<VersionDiff | null>(null)
const diffLoading = ref(false)
const diffError = ref<string | null>(null)
const locations = ref<Record<string, EvidenceLocation>>({})
const locationErrors = ref<Record<string, string>>({})

/** E16-8：申请活动时间线（只读；每条事件都有真实时间与来源）。 */
const timeline = ref<TimelineEvent[]>([])
const timelineLoading = ref(false)
const timelineError = ref<string | null>(null)

/** E16-4：用户手动报告进展（全部为 user_reported 自述）。 */
type ReportEvent = 'delivered' | 'completed' | 'failed' | 'withdrawn'
const reportEvent = ref<ReportEvent>('delivered')
const reportNote = ref('')
const reportAppliedAt = ref<Date | null>(null)
const reporting = ref(false)
const reportNotice = ref<{ type: 'success' | 'error' | 'warning'; text: string } | null>(null)

/** 匹配判定中文文案（与匹配页口径一致）。 */
const VERDICT_TEXT: Record<string, string> = {
  matched: '已满足',
  partially_matched: '部分满足',
  not_matched: '不满足',
  insufficient_evidence: '证据不足',
  conflicting_evidence: '证据冲突'
}
function verdictText(value: string | null | undefined): string {
  if (!value) return '—'
  return VERDICT_TEXT[value] ?? value
}

const reportEventLabels: Record<ReportEvent, string> = {
  delivered: '报告已投递',
  completed: '报告完成',
  failed: '报告失败',
  withdrawn: '撤回申请'
}

/** 申请来源中文（manual → 手动录入，user_reported → 用户自述）。 */
const sourceLabels: Record<string, string> = {
  manual: '手动录入',
  user_reported: '用户自述'
}

/** 追溯面板里的事实枚举中文（与事实库口径一致）。 */
const TRACE_VERIFICATION_TEXT: Record<string, string> = {
  verified: '已确认',
  needs_review: '待审核',
  rejected: '已拒绝',
  superseded: '已被新版本取代'
}

const TRACE_SOURCE_TEXT: Record<string, string> = {
  resume_parsed: '简历解析',
  user_provided: '我的陈述',
  ai_extracted: 'AI 抽取'
}

const EVIDENCE_TYPE_TEXT: Record<string, string> = {
  resume_excerpt: '简历原文摘录',
  user_statement: '用户陈述',
  supporting_doc: '证明材料'
}

/** 时间线进展事件（event=…）中文。 */
const PROGRESS_EVENT_TEXT: Record<string, string> = {
  delivered: '已投递',
  completed: '已完成',
  failed: '已失败',
  withdrawn: '撤回'
}

/** 生成方式（generator 标识）中文；未识别的标识原样展示，空值为 —。 */
function generatorText(value: string | null | undefined): string {
  if (!value) return '—'
  if (value.includes('local-template')) return '本地规则模板'
  if (value.includes('jd-tailored')) return 'JD 优化规则模板'
  if (value === 'manual-create') return '手动创建'
  if (value === 'manual-edit') return '手动编辑'
  return value
}

/** 审批审计原因（reason 标识）中文；未识别的原样展示。 */
const APPROVAL_REASON_TEXT: Record<string, string> = {
  expired: '已过期',
  content_mismatch: '内容不一致',
  superseded_by_new_approval: '被新批准取代'
}

/** 时间线事件标题里的英文类别（如「材料版本 v1（resume）」）→ 中文。 */
function timelineLabelText(label: string): string {
  return label.replace(/（(resume|cover|greeting|reply)）/g, (_match, kind: string) =>
    `（${kindLabels[kind] ?? kind}）`
  )
}

/** 时间线事件说明：把服务端返回的技术串翻成白话；未命中的原样保留，不丢信息。 */
function timelineDetailText(detail: string | null): string {
  if (!detail) return ''
  const raw = detail.trim()
  // 进展审计摘要：event=delivered;status=drafted->drafted;source=user_reported
  const progress = /^event=([a-z_]+);status=([a-z_>-]+);source=([a-z_]+)$/.exec(raw)
  if (progress) {
    const eventText = PROGRESS_EVENT_TEXT[progress[1]] ?? progress[1]
    const statusPath = progress[2]
      .split('->')
      .map((part) => statusLabels[part] ?? part)
      .join(' → ')
    const sourceText = sourceLabels[progress[3]] ?? progress[3]
    return `记录为「${eventText}」 · 申请状态：${statusPath} · 来源：${sourceText}`
  }
  // 申请创建：来源 manual
  const created = /^来源 ([a-z_]+)$/.exec(raw)
  if (created) return `来源：${sourceLabels[created[1]] ?? created[1]}`
  // 材料版本：原因 create · generator manual-create
  const version = /^原因 ([a-z_]+)(?: · generator (.+))?$/.exec(raw)
  if (version) {
    const cause = causeLabels[version[1]] ?? version[1]
    return version[2]
      ? `原因：${cause} · 生成方式：${generatorText(version[2])}`
      : `原因：${cause}`
  }
  // 审批审计：审批 #1 · 材料版本 v1 · reason
  const approval = /^审批 #(\d+) · 材料版本 v(\d+)(?: · (.+))?$/.exec(raw)
  if (approval) {
    const reason = approval[3] ? (APPROVAL_REASON_TEXT[approval[3]] ?? approval[3]) : null
    return `审批 #${approval[1]} · 材料版本 v${approval[2]}` + (reason ? ` · ${reason}` : '')
  }
  // 派生事件里的英文技术标记
  return raw.replace(/（user_reported）/g, '')
}

const applicationId = computed(() => {
  const raw = route.params.applicationId
  return typeof raw === 'string' && /^\d+$/.test(raw) ? Number(raw) : null
})

const jobInfo = computed(() => {
  if (!detail.value) return ''
  const job = jobs.value.find((item) => item.id === detail.value!.jobId)
  return job ? `${job.company} · ${job.title}` : `职位 #${detail.value.jobId}`
})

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
    if (applicationId.value === null) {
      pageState.value = 'notfound'
      return
    }
    pageState.value = 'ready'
    await loadAll()
    try {
      jobs.value = (await listJobs({ pageSize: 100 })).items
    } catch {
      // 名称映射失败不影响详情本身
    }
  } catch (error) {
    pageState.value = 'error'
    pageError.value = error instanceof ApiError ? error.toDisplayText() : '身份加载失败'
  }
})

async function loadAll(): Promise<void> {
  try {
    detail.value = await getApplication(applicationId.value!)
    versions.value = await listApplicationVersions(applicationId.value!)
    await loadLatestMatch()
    await loadCurrentPointers()
    await loadRefs()
    await loadApprovals()
    await loadTimeline()
  } catch (error) {
    if (error instanceof ApiError && error.httpStatus === 404) {
      pageState.value = 'notfound'
    } else {
      pageState.value = 'error'
      pageError.value = error instanceof ApiError ? error.toDisplayText() : '申请详情加载失败'
    }
  }
}

/**
 * 加载当前职位的最新匹配记录，作为 JD 定向优化的命中信息源。
 * 失败不阻塞详情页——只是"JD 优化"入口不可用，并如实展示原因。
 */
async function loadLatestMatch(): Promise<void> {
  latestMatch.value = null
  if (detail.value === null) return
  try {
    const page = await listMatches({ jobId: detail.value.jobId, pageSize: 1 })
    latestMatch.value = page.items[0] ?? null
  } catch {
    // 匹配列表不可达时保持 null，不伪造可用匹配
  }
}

/** E16-8：时间线加载失败单独提示，不伪装成"没有活动"。 */
async function loadTimeline(): Promise<void> {
  if (applicationId.value === null) return
  timelineLoading.value = true
  try {
    timeline.value = await getApplicationTimeline(applicationId.value)
    timelineError.value = null
  } catch (error) {
    timelineError.value =
      error instanceof ApiError ? error.toDisplayText() : '活动时间线加载失败'
  } finally {
    timelineLoading.value = false
  }
}

/**
 * E16-4：用户报告进展（全部 user_reported 自述）。
 * withdrawn 为终态，需二次确认；报告成功后重拉详情与时间线（服务端为准）。
 */
async function submitReport(): Promise<void> {
  if (applicationId.value === null || reporting.value) return
  const event = reportEvent.value
  if (event === 'withdrawn') {
    try {
      await ElMessageBox.confirm(
        '确认撤回该申请？撤回会把申请状态记为 withdrawn（终态，之后不能再变更），'
          + '记录来源为用户自述（user_reported）。',
        '撤回需二次确认',
        { type: 'warning', confirmButtonText: '确认撤回', cancelButtonText: '取消' }
      )
    } catch {
      return
    }
  }
  reporting.value = true
  reportNotice.value = null
  try {
    const result = await reportApplicationProgress(applicationId.value, event, {
      appliedAt: event === 'delivered' && reportAppliedAt.value
        ? reportAppliedAt.value.toISOString()
        : undefined,
      note: reportNote.value.trim() || undefined
    })
    detail.value = await getApplication(applicationId.value)
    await loadTimeline()
    reportNote.value = ''
    reportAppliedAt.value = null
    reportNotice.value = {
      type: 'success',
      text: `${reportEventLabels[event]}成功：${result.notice}`
    }
  } catch (error) {
    reportNotice.value = {
      type: 'error',
      text: error instanceof ApiError ? error.toDisplayText() : '报告失败，请稍后重试'
    }
  } finally {
    reporting.value = false
  }
}

/**
 * E15-4：当前版本指针由服务端下发。加载失败时清空指针并如实提示，
 * 此时"当前版本"一律不可判定（批准入口禁用），不回退到按最大 versionNo 猜测。
 */
async function loadCurrentPointers(): Promise<void> {
  if (applicationId.value === null) return
  try {
    currentPointers.value = await listCurrentVersions(applicationId.value)
    pointerError.value = null
  } catch (error) {
    currentPointers.value = []
    pointerError.value =
      error instanceof ApiError ? error.toDisplayText() : '当前版本指针加载失败'
  }
}

/** 拉取审批列表（只读；失败不清空既有列表，也不伪装成"没有审批"）。 */
async function loadApprovals(): Promise<void> {
  if (applicationId.value === null) return
  try {
    approvals.value = await listApprovals(applicationId.value)
    approvalsError.value = null
  } catch (error) {
    approvalsError.value =
      error instanceof ApiError ? error.toDisplayText() : '审批状态加载失败'
  }
}

/**
 * E15-4：当前版本判定只认服务端下发的当前版本指针，不按最大 versionNo 自行推断。
 * 指针加载失败时一律返回 false（禁止把任何版本当作"当前版本"去审批）。
 */
function isCurrentVersion(version: ApplicationVersionView): boolean {
  if (pointerError.value !== null) return false
  return currentPointers.value.some(
    (pointer) => pointer.kind === version.kind && pointer.versionId === version.id
  )
}

/** 服务端当前版本号（用于展示，不是判定依据）。 */
function currentVersionNo(kind: string): number | null {
  return currentPointers.value.find((pointer) => pointer.kind === kind)?.versionNo ?? null
}

/** 某版本对应的审批记录（同 kind 同 versionNo；唯一键决定最多一条）。 */
function approvalFor(version: ApplicationVersionView): ApprovalView | null {
  return (
    approvals.value.find(
      (item) => item.contentType === version.kind && item.versionNo === version.versionNo
    ) ?? null
  )
}

/** 审批状态文案（区分"已批准且仍是当前内容"与"已批准但已被更新版本取代"）。 */
function approvalHint(version: ApplicationVersionView): string {
  const row = approvalFor(version)
  if (!row) return '未审批'
  const label = approvalStatusLabels[row.status] ?? row.status
  if (row.status !== 'approved') return label
  return isCurrentVersion(version)
    ? '已批准（当前内容）'
    : '已批准（已被更新版本取代）'
}

function approvalTagType(version: ApplicationVersionView): 'success' | 'warning' | 'info' | 'danger' {
  const row = approvalFor(version)
  if (!row) return 'info'
  if (row.status === 'approved') {
    return isCurrentVersion(version) ? 'success' : 'warning'
  }
  return row.status === 'consumed' ? 'info' : 'danger'
}

/** 打开版本审查抽屉：完整正文 + 来源 + 该版本自己的 Claim 引用与追溯（不是当前版本的）。 */
async function openVersion(version: ApplicationVersionView): Promise<void> {
  if (applicationId.value === null) return
  versionDialogVisible.value = true
  selectedVersion.value = version
  selectedRefs.value = []
  versionError.value = null
  versionTrace.value = null
  traceError.value = null
  versionDiff.value = null
  diffError.value = null
  locations.value = {}
  locationErrors.value = {}
  versionLoading.value = true
  try {
    selectedVersion.value = await getApplicationVersion(applicationId.value, version.id)
    selectedRefs.value = await listGenerationRefs(applicationId.value, version.id)
  } catch (error) {
    versionError.value =
      error instanceof ApiError ? error.toDisplayText() : '版本详情加载失败'
  } finally {
    versionLoading.value = false
  }
  await loadVersionTrace(version.id)
  await loadVersionDiff(version.id)
}

/** E15-6：追溯该版本自己的引用快照；失败如实提示，不伪造空列表。 */
async function loadVersionTrace(versionId: number): Promise<void> {
  if (applicationId.value === null) return
  traceLoading.value = true
  try {
    versionTrace.value = await getVersionTrace(applicationId.value, versionId)
    traceError.value = null
  } catch (error) {
    versionTrace.value = null
    traceError.value =
      error instanceof ApiError ? error.toDisplayText() : '引用追溯加载失败'
  } finally {
    traceLoading.value = false
  }
}

/** E.20-A：加载该版本与上一版的差异；失败如实提示，不伪造"无差异"。 */
async function loadVersionDiff(versionId: number): Promise<void> {
  if (applicationId.value === null) return
  diffLoading.value = true
  try {
    versionDiff.value = await getVersionDiff(applicationId.value, versionId)
    diffError.value = null
  } catch (error) {
    versionDiff.value = null
    diffError.value = error instanceof ApiError ? error.toDisplayText() : '版本对比加载失败'
  } finally {
    diffLoading.value = false
  }
}

/** 差异摘要（只陈述统计与哈希事实，不评价内容好坏）。 */
function diffSummaryText(diff: VersionDiff): string {
  if (diff.base === null) return '没有更早的版本可对比'
  if (!diff.contentChanged) {
    return `与 v${diff.base.versionNo} 完全一致（content_hash 相同）`
  }
  return `与 v${diff.base.versionNo} 相比：新增 ${diff.addedLines} 行、删除 ${diff.removedLines} 行、未变 ${diff.unchangedLines} 行`
}

/** 差异补充说明：哈希是否变化、引用是否变化、明细是否截断。 */
function diffDetailText(diff: VersionDiff): string {
  const parts: string[] = []
  parts.push(
    diff.contentHashEqual
      ? 'content_hash 未变'
      : 'content_hash 已变化——审批绑定哈希，新内容需要重新批准'
  )
  if (diff.referencesChanged) parts.push('引用的事实集合也发生了变化')
  if (diff.linesTruncated) parts.push('明细过长已截断，统计数字仍为全量')
  return parts.join('；')
}

/** 按需调用 E.13 定位接口；失败展示服务端真实原因，不猜测、不伪造。 */
async function showEvidenceLocation(evidenceId: string): Promise<void> {
  try {
    locations.value[evidenceId] = await getEvidenceLocation(evidenceId)
    delete locationErrors.value[evidenceId]
  } catch (error) {
    locationErrors.value[evidenceId] =
      error instanceof ApiError ? error.toDisplayText() : '原文定位失败'
  }
}

/** 证据定位失败原因文案（服务端真实 reason，不由前端编造）。 */
function evidenceLocationFailure(reason: string | null): string {
  return reason === null ? '原文定位失败' : locationFailureText(reason)
}

const currentVersion = computed(() => {
  // E15-4：只认服务端当前版本指针，不按最大 versionNo 自行推断
  if (pointerError.value !== null) return null
  const pointer = currentPointers.value.find((item) => item.kind === editKind.value)
  if (!pointer) return null
  return versions.value.find((item) => item.id === pointer.versionId) ?? null
})

const refsVersionId = computed(() =>
  refsFor.value === null ? null : refsFor.value.id
)

const refsFor = computed(() => currentVersion.value)

async function loadRefs(): Promise<void> {
  if (refsVersionId.value === null) {
    refs.value = []
    return
  }
  refsLoading.value = true
  try {
    refs.value = await listGenerationRefs(applicationId.value!, refsVersionId.value)
  } catch {
    refs.value = []
  } finally {
    refsLoading.value = false
  }
}

function switchKind(kind: string): void {
  editKind.value = kind
  // E15-4：编辑框内容取服务端当前版本指针指向的版本，不按最大 versionNo 猜
  editText.value = currentVersion.value?.content ?? ''
  void loadRefs()
}

function startEdit(): void {
  editText.value = currentVersion.value?.content ?? ''
}

/** 生成材料草稿（真实 API；本地规则模板，非大模型；生成 ≠ 批准）。 */
async function generateDraft(): Promise<void> {
  if (applicationId.value === null || generating.value) return
  generating.value = true
  genNotice.value = null
  try {
    const outcome = await generateMaterial(
      applicationId.value,
      editKind.value,
      undefined,
      editKind.value === 'reply' ? hrMessage.value : undefined
    )
    // 只有服务器返回的新版本才算成功：重新拉版本列表与当前版本指针（不做乐观更新）
    versions.value = await listApplicationVersions(applicationId.value)
    await loadCurrentPointers()
    editText.value = outcome.content
    editNotice.value = null
    genNotice.value = {
      type: 'success',
      text: `已生成 v${outcome.versionNo} 草稿（${generatorText(outcome.generator)}，非大模型）。`
        + '草稿不等于批准，批准也不等于投递——请核对后编辑或审批。'
    }
    await loadRefs()
  } catch (error) {
    genNotice.value = {
      type: 'error',
      text: isVersionLimitError(error)
        ? '该材料类型的版本已达上限（50 个），无法继续生成。历史版本不会被删除——'
          + '如仍需新内容，请新建申请。'
        : error instanceof ApiError
          ? error.toDisplayText()
          : '生成失败；未创建任何材料版本'
    }
  } finally {
    generating.value = false
  }
}

/**
 * 打开面试准备（P1-4）：基于已确认事实 + 该职位最新匹配报告的确定性问答草稿。
 * 只读、不修改任何材料/事实；无匹配报告时服务端返回 404，页面如实提示。
 */
async function openInterviewPrep(): Promise<void> {
  if (applicationId.value === null || prepLoading.value) return
  prepVisible.value = true
  prepLoading.value = true
  prepError.value = null
  prep.value = null
  try {
    prep.value = await getInterviewPrep(applicationId.value)
  } catch (error) {
    prepError.value = error instanceof ApiError ? error.toDisplayText() : '面试准备加载失败'
  } finally {
    prepLoading.value = false
  }
}

/**
 * 导出当前材料版本（ATS 友好 DOCX / PDF）。
 * 内容来自服务端落库的当前版本原文，导出只做排版包装；文件名按 kind + 版本号。
 */
async function exportCurrentVersion(format: 'docx' | 'pdf'): Promise<void> {
  if (applicationId.value === null || currentVersion.value === null || exporting.value !== null) return
  exporting.value = format
  exportNotice.value = null
  try {
    const blob = await exportApplicationVersion(applicationId.value, currentVersion.value.id, format)
    const url = URL.createObjectURL(blob)
    const anchor = document.createElement('a')
    anchor.href = url
    anchor.download = `jobpilot-${currentVersion.value.kind}-v${currentVersion.value.versionNo}.${format}`
    document.body.appendChild(anchor)
    anchor.click()
    anchor.remove()
    URL.revokeObjectURL(url)
    exportNotice.value = {
      type: 'success',
      text: `已导出 v${currentVersion.value.versionNo} ${format.toUpperCase()}（内容来自服务端当前版本原文，未改写）。`
    }
  } catch (error) {
    exportNotice.value = {
      type: 'error',
      text: error instanceof ApiError ? error.toDisplayText() : '导出失败，请稍后重试'
    }
  } finally {
    exporting.value = null
  }
}

/**
 * JD 定向优化：按既有匹配报告重排事实 + 标注命中 + 匹配摘要，生成一份新的简历草稿。
 * 事实原文逐字保留（服务端保证），这里只传 jdTailored=true 与 matchId。
 */
async function generateJdTailored(): Promise<void> {
  if (applicationId.value === null || generating.value) return
  if (latestMatch.value === null) {
    genNotice.value = { type: 'error', text: '当前职位没有匹配记录，无法做 JD 定向优化；请先发起匹配。' }
    return
  }
  generating.value = true
  genNotice.value = null
  try {
    const outcome = await generateMaterial(
      applicationId.value,
      'resume',
      latestMatch.value.id,
      undefined,
      true
    )
    versions.value = await listApplicationVersions(applicationId.value)
    await loadCurrentPointers()
    editText.value = outcome.content
    editNotice.value = null
    genNotice.value = {
      type: 'success',
      text: `已生成 v${outcome.versionNo} JD 优化草稿（${generatorText(outcome.generator)}）。`
        + '事实原文未改写，仅按 JD 相关度重排并标注命中；草稿不等于批准，请核对后审批。'
    }
    await loadRefs()
  } catch (error) {
    genNotice.value = {
      type: 'error',
      text: isVersionLimitError(error)
        ? '该材料类型的版本已达上限（50 个），无法继续生成。'
        : error instanceof ApiError
          ? error.toDisplayText()
          : 'JD 优化生成失败；未创建任何材料版本'
    }
  } finally {
    generating.value = false
  }
}

async function saveEdit(): Promise<void> {
  if (applicationId.value === null || editing.value) return
  if (editText.value.trim().length === 0) {
    editNotice.value = { type: 'warning', text: '材料内容不能为空白' }
    return
  }
  editing.value = true
  editNotice.value = null
  try {
    // 只有服务器返回的新版本才算成功；失败保留输入
    const created = await editApplicationContent(
      applicationId.value, editKind.value, editText.value)
    versions.value = await listApplicationVersions(applicationId.value!)
    await loadCurrentPointers()
    editText.value = created.content
    editNotice.value = {
      type: 'success',
      text: `已保存为版本 v${created.versionNo}（${kindLabels[created.kind] ?? created.kind}），历史版本原样保留`
    }
    await loadRefs()
  } catch (error) {
    editNotice.value = {
      type: 'error',
      text: isVersionLimitError(error)
        ? '该材料类型的版本已达上限（50 个），无法再保存为新版本。你当前的编辑内容仍保留在下方'
          + '输入框中（不会丢失）；历史 50 个版本完整保留，如需继续修改请新建申请。'
        : error instanceof ApiError
          ? error.toDisplayText()
          : '保存失败，已保留您的编辑内容'
    }
  } finally {
    editing.value = false
  }
}
</script>

<template>
  <section class="page">
    <header class="page-head">
      <el-button link type="primary" @click="router.push('/applications')">← 返回申请列表</el-button>
    </header>

    <el-card v-if="pageState === 'loading'" shadow="never" class="page-card">
      <el-skeleton :rows="4" animated />
    </el-card>

    <el-alert v-else-if="pageState === 'unauthenticated'" type="info" :closable="false" show-icon
      title="尚未登录">
      <el-button type="primary" size="small" class="mt8"
        @click="router.push({ name: 'login', query: { redirect: route.fullPath } })">去登录</el-button>
    </el-alert>

    <el-alert v-else-if="pageState === 'notfound'" type="info" :closable="false" show-icon
      title="申请不存在，或不属于当前账号。" />

    <el-alert v-else-if="pageState === 'error'" type="error" :closable="false" show-icon
      title="加载失败" :description="pageError ?? undefined" />

    <template v-else-if="detail">
      <el-card shadow="never" class="page-card">
        <template #header>
          <div class="card-head">
            <span>{{ jobInfo }}</span>
            <el-tag size="small">{{ statusLabels[detail.status] ?? detail.status }}</el-tag>
          </div>
        </template>
        <el-descriptions :column="isNarrow ? 1 : 2" border size="small">
          <el-descriptions-item label="申请编号">#{{ detail.id }}</el-descriptions-item>
          <el-descriptions-item label="关联职位">{{ jobInfo }}（职位 #{{ detail.jobId }}）</el-descriptions-item>
          <el-descriptions-item label="关联简历版本">
            {{ detail.resumeVersionId ? '版本 #' + detail.resumeVersionId : '—（未绑定）' }}
          </el-descriptions-item>
          <el-descriptions-item label="匹配报告">
            <el-button link type="primary" size="small"
              @click="router.push('/matches')">前往匹配页查看</el-button>
          </el-descriptions-item>
          <el-descriptions-item label="来源">{{ sourceLabels[detail.source] ?? detail.source }}</el-descriptions-item>
          <!-- E16-3/E16-9：投递记录与来源是独立维度；来源为空显示"来源未记录"，不推断 -->
          <el-descriptions-item label="投递记录">
            <template v-if="detail.appliedAt">
              已投递（自述）· {{ formatDateTime(detail.appliedAt) }}
              <el-tag size="small" type="warning">本人记录</el-tag>
            </template>
            <span v-else class="hint">未记录投递</span>
          </el-descriptions-item>
          <el-descriptions-item label="完成来源">
            {{ completionSourceText(detail.completionSource) }}
          </el-descriptions-item>
          <el-descriptions-item v-if="detail.completionNote" label="完成备注">
            {{ detail.completionNote }}
          </el-descriptions-item>
          <el-descriptions-item v-if="detail.failureReason" label="失败原因">
            {{ detail.failureReason }}
          </el-descriptions-item>
        </el-descriptions>
        <el-alert class="mt8" type="info" :closable="false" show-icon
          title="材料、审批、申请、投递是四件不同的事"
          description="材料已批准不等于已投递；你记录的投递进展未经平台验证，仅作本人跟踪。" />
        <el-alert v-if="detail.versionHistoryLostLikely" class="mt8" type="warning" :closable="false" show-icon
          title="版本历史可能已丢失"
          description="该申请当前没有任何版本记录——历史可能因服务重启、存储模式或异常不可用。你可以重新编辑材料生成新版本；事实引用快照同样以服务端当前数据为准。" />
        <el-alert v-else-if="persistentStorage" class="mt8" type="info" :closable="false" show-icon
          title="材料版本与事实引用已保存，服务重启后仍保留。"
          description="审批记录同样保存；批准不等于已投递。" />
        <el-alert v-else class="mt8" type="info" :closable="false" show-icon
          title="当前为内存存储模式：材料版本历史会随服务重启丢失；申请记录本身已持久化。"
          description="你随时可以重新编辑材料生成新版本；历史版本在本次服务运行期间只读保留。" />
      </el-card>

      <el-card shadow="never" class="page-card">
        <template #header>
          <div class="card-head">
            <span>申请材料</span>
            <el-select v-model="editKind" size="small" style="width: 140px" @change="switchKind">
              <el-option label="简历材料" value="resume" />
              <el-option label="求职信" value="cover" />
              <el-option label="打招呼语" value="greeting" />
              <el-option label="回复" value="reply" />
            </el-select>
          </div>
        </template>
        <template v-if="currentVersion">
          <el-alert type="info" :closable="false" show-icon class="mb8"
            title="生成前核对（用户主动操作，不自动生成）"
            :description="'当前职位：' + jobInfo + '（职位 #' + detail.jobId + '） · 申请 #' + detail.id + ' · 材料类型：' + (kindLabels[editKind] ?? editKind) + ' · 操作：生成草稿（本地规则模板，非大模型）'" />
          <p class="hint">
            当前版本 v{{ currentVersion.versionNo }}（{{ kindLabels[currentVersion.kind] ?? currentVersion.kind }}）·
            生成方式：{{ generatorText(currentVersion.generator) }} ·
            内容哈希 {{ currentVersion.contentHash.slice(0, 16) }}…
          </p>
          <div class="actions mt8">
            <el-button size="small" :loading="exporting === 'docx'" :disabled="exporting !== null"
              @click="exportCurrentVersion('docx')">导出 DOCX</el-button>
            <el-button size="small" :loading="exporting === 'pdf'" :disabled="exporting !== null"
              @click="exportCurrentVersion('pdf')">导出 PDF</el-button>
            <span class="hint">ATS 友好：线性纯文本，原文不改写</span>
          </div>
          <el-alert v-if="exportNotice" class="mt8" :type="exportNotice.type" :closable="false" show-icon
            :title="exportNotice.text" />
          <el-input v-model="editText" type="textarea" :rows="10" maxlength="200000" show-word-limit
            placeholder="申请材料正文" />
          <template v-if="editKind === 'reply'">
            <p class="hint mt8">HR 最新消息（可选，不可信输入）</p>
            <el-input v-model="hrMessage" type="textarea" :rows="4" maxlength="4000" show-word-limit
              placeholder="粘贴 HR 的最新消息" />
            <p class="hint">
              HR 消息仅用于生成回复建议，不会自动发送；原文不会回显到材料正文，
              回复只根据你已确认的事实整理。发送前请人工核对。
            </p>
          </template>
          <div class="actions">
            <el-button type="primary" :loading="editing" :disabled="generating" @click="saveEdit">
              保存为新版本
            </el-button>
            <el-button @click="startEdit">还原当前版本</el-button>
            <el-button :loading="generating" :disabled="editing" @click="generateDraft">
              生成草稿（规则模板）
            </el-button>
            <el-button v-if="editKind === 'resume'" type="success" plain
              :loading="generating" :disabled="editing || latestMatch === null"
              @click="generateJdTailored">
              按 JD 优化简历
            </el-button>
            <el-button type="primary" plain :loading="prepLoading"
              :disabled="editing || generating" @click="openInterviewPrep">
              面试准备
            </el-button>
          </div>
          <p class="hint mt8">
            生成草稿使用你已确认的事实（本地规则模板，非大模型）；没有可用事实时会被拒绝（不产生版本）。
            生成成功只代表草稿，仍需你核对与人工审批。
          </p>
          <p v-if="editKind === 'resume'" class="hint">
            <template v-if="latestMatch">
              按 JD 优化：依据该职位的匹配报告（#{{ latestMatch.id }}，{{ verdictText(latestMatch.verdict) }}），
              将已确认事实按 JD 相关度重排并标注命中要求与关键词，附匹配摘要。
              <strong>事实原文逐字保留，不改写、不新增</strong>；生成后仍需人工核对与审批。
            </template>
            <template v-else>
              当前职位暂无匹配记录——先到「职位匹配」发起匹配，才能按 JD 优化简历。
            </template>
          </p>
          <el-alert v-if="genNotice" class="mt8" :type="genNotice.type" :closable="false" show-icon
            :title="genNotice.text" />
          <el-alert v-if="editNotice" class="mt8" :type="editNotice.type" :closable="false" show-icon
            :title="editNotice.text" />
        </template>
        <el-empty v-else description="该申请还没有材料版本" />
      </el-card>

      <!-- E15-8：审批前核对（完整正文 + 当前版本号 + 材料类型 + 引用 + 绑定哈希） -->
      <el-card shadow="never" class="page-card">
        <template #header>审批前核对（当前版本）</template>
        <el-alert v-if="pointerError" type="warning" :closable="false" show-icon
          title="当前版本指针加载失败，无法判定可审批版本" :description="pointerError" />
        <template v-else-if="currentVersion">
          <el-descriptions :column="isNarrow ? 1 : 2" border size="small">
            <el-descriptions-item label="申请编号">#{{ detail.id }}</el-descriptions-item>
            <el-descriptions-item label="职位">{{ jobInfo }}（#{{ detail.jobId }}）</el-descriptions-item>
            <el-descriptions-item label="材料类型">
              {{ kindLabels[currentVersion.kind] ?? currentVersion.kind }}
            </el-descriptions-item>
            <el-descriptions-item label="当前版本号">
              v{{ currentVersion.versionNo }}
            </el-descriptions-item>
            <el-descriptions-item label="审批绑定哈希" :span="2">
              <span class="mono">{{ currentVersion.contentHash }}</span>
            </el-descriptions-item>
          </el-descriptions>
          <h4 class="section-title">完整材料正文（批准将精确绑定当前版本内容）</h4>
          <pre class="content-block">{{ currentVersion.content || '（空正文）' }}</pre>
          <h4 class="section-title">本版本 Claim 引用（{{ refs.length }} 条）</h4>
          <el-empty v-if="refs.length === 0"
            description="本版本没有已追溯引用（手动编辑不会伪造引用）" />
          <el-table v-else :data="refs" size="small" border>
            <el-table-column prop="bulletIndex" label="条目" width="70" />
            <el-table-column prop="claimId" label="事实 ID" min-width="200" />
            <el-table-column label="证据" width="160">
              <template #default="{ row }">{{ row.evidenceId ?? '—（无锚点）' }}</template>
            </el-table-column>
          </el-table>
          <p class="hint mt8">
            只有当前版本可发起批准。<b>批准 ≠ 已投递</b>：本系统不自动投递，批准也不会标记"已投递"。
          </p>
          <h4 class="section-title">材料核验（三态只读）</h4>
          <VerificationPanel
            v-if="applicationId !== null"
            :application-id="applicationId"
            :version-id="currentVersion.id"
            :version-no="currentVersion.versionNo"
            :kind="currentVersion.kind"
          />
        </template>
        <el-empty v-else description="该材料类型暂无服务端确认的当前版本，无法审批" />
      </el-card>

      <!-- E.6-D：人工审批区域（真实 API；无消费/投递入口；可靠性如实标注） -->
      <!-- E.10-C / N-6：审批状态变化后通知本页刷新"版本审批状态"列（只重新拉取，不本地推断） -->
      <!-- E15-4：传入服务端当前版本指针，审批面板不再按最大 versionNo 自行推断 -->
      <ApprovalPanel
        v-if="applicationId !== null"
        :application-id="applicationId"
        :versions="versions"
        :kind="editKind"
        :current-version-id="currentVersion?.id ?? null"
        :persistence-mode="detail.persistenceMode"
        @changed="loadApprovals"
      />

      <el-card shadow="never" class="page-card">
        <template #header>事实引用记录（版本保存时定格；历史不可变）</template>
        <el-alert v-if="persistentStorage" type="info" :closable="false" show-icon class="mb8"
          title="事实引用快照已保存，服务重启后仍保留。" />
        <el-alert v-else type="info" :closable="false" show-icon class="mb8"
          title="当前为内存存储模式：引用快照与版本历史会随服务重启丢失。" />
        <div v-loading="refsLoading">
          <el-empty v-if="refs.length === 0 && currentVersion"
            description="本版本尚无已追溯引用。手动编辑的材料无法自动识别实际使用的 Claim——只有经生成流程（E.6-B）产出的材料会记录引用，且不会伪造。" />
          <el-table v-else :data="refs" size="small" border>
            <el-table-column prop="bulletIndex" label="条目序号" width="90" />
            <el-table-column prop="claimId" label="事实 ID" min-width="200" />
            <el-table-column label="证据" width="140">
              <template #default="{ row }">
                {{ row.evidenceId ?? '—（无证据锚点）' }}
              </template>
            </el-table-column>
            <el-table-column label="角色" width="110">
              <template #default="{ row }">{{ row.role === 'primary' ? '主证据' : '辅助证据' }}</template>
            </el-table-column>
          </el-table>
        </div>
      </el-card>

      <el-card shadow="never" class="page-card">
        <template #header>
          <div class="card-head">
            <span>历史版本（只读，永不覆盖）</span>
            <el-button size="small" @click="loadAll">刷新</el-button>
          </div>
        </template>
        <el-alert v-if="approvalsError" class="mb8" type="warning" :closable="false" show-icon
          title="审批状态加载失败，下列审批状态可能不是最新" :description="approvalsError" />
        <el-empty v-if="versions.length === 0" description="没有版本记录" />
        <el-table v-else :data="versions" size="small" border>
          <el-table-column prop="versionNo" label="版本" width="70" />
          <!-- E15-4：是否当前版本由服务端指针判定，不按最大 versionNo 推断 -->
          <el-table-column label="是否当前" width="100">
            <template #default="{ row }">
              <el-tag size="small" :type="isCurrentVersion(row) ? 'success' : 'info'">
                {{ isCurrentVersion(row) ? '当前' : '历史' }}
              </el-tag>
            </template>
          </el-table-column>
          <el-table-column label="类型" width="100">
            <template #default="{ row }">{{ kindLabels[row.kind] ?? row.kind }}</template>
          </el-table-column>
          <el-table-column label="来源" width="110">
            <template #default="{ row }">{{ causeLabels[row.cause] ?? row.cause ?? '—' }}</template>
          </el-table-column>
          <el-table-column label="审批状态" min-width="190">
            <template #default="{ row }">
              <el-tag size="small" :type="approvalTagType(row)">{{ approvalHint(row) }}</el-tag>
            </template>
          </el-table-column>
          <el-table-column prop="generator" label="生成方式" width="170" show-overflow-tooltip>
            <template #default="{ row }">{{ generatorText(row.generator) }}</template>
          </el-table-column>
          <el-table-column prop="createdAt" label="创建时间" width="190">
            <template #default="{ row }">{{ formatDateTime(row.createdAt) }}</template>
          </el-table-column>
          <el-table-column label="操作" width="110">
            <template #default="{ row }">
              <el-button size="small" link type="primary" @click="openVersion(row)">查看正文</el-button>
            </template>
          </el-table-column>
        </el-table>
        <p class="hint mt8">
          审批入口只对"当前版本"开放（见上方人工审批区）；旧版本仅可查看——
          服务端对非当前版本的批准一律拒绝（42210），前端隐藏按钮不是授权依据。
        </p>
      </el-card>

      <!-- E16-8：申请活动时间线（真实时间与来源；derived=由当前记录派生并显式标注） -->
      <el-card shadow="never" class="page-card">
        <template #header>
          <div class="card-head">
            <span>申请活动时间线</span>
            <el-button size="small" :loading="timelineLoading" @click="loadTimeline">刷新</el-button>
          </div>
        </template>
        <el-alert v-if="timelineError" type="warning" :closable="false" show-icon
          title="活动时间线加载失败" :description="timelineError" />
        <div v-else v-loading="timelineLoading">
          <el-empty v-if="timeline.length === 0" description="还没有活动记录" />
          <el-timeline v-else>
            <el-timeline-item v-for="(event, index) in timeline" :key="index"
              :timestamp="formatDateTime(event.time)" placement="top">
              <div class="timeline-head">
                <strong>{{ timelineLabelText(event.label) }}</strong>
                <el-tag size="small" :type="timelineSourceTagType(event.source)">
                  {{ event.source === 'user_reported' ? '用户自述' : '系统记录' }}
                </el-tag>
                <el-tag v-if="event.derived" size="small" type="warning">由当前记录派生</el-tag>
              </div>
              <p v-if="event.detail" class="hint">{{ timelineDetailText(event.detail) }}</p>
            </el-timeline-item>
          </el-timeline>
          <p class="hint mt8">
            时间线只展示真实发生的记录：系统记录（创建 / 材料版本 / 审批审计）与用户自述分开展示；
            不会把审批事件解释成招聘平台事件，也不会把不存在的事件补成历史。
            「由当前记录派生」表示进展审计不可用{{ persistentStorage ? '' : '（内存承载、重启丢失）' }}，事件由申请当前真实记录生成。
          </p>
        </div>
      </el-card>

      <!-- E16-4：用户手动记录进展（全部为 user_reported 自述；终态保护由后端保证） -->
      <el-card shadow="never" class="page-card">
        <template #header>手动记录申请进展（用户自述）</template>
        <el-alert type="warning" :closable="false" show-icon class="mb8"
          title="以下为你自己记录的进展，未经平台验证"
          description="记录已投递不等于平台确认投递；报告完成 / 失败 / 撤回只写入本申请的自述记录，不会自动登录招聘平台、不会自动投递、不会发送任何消息。终态（已完成 / 已失败 / 撤回）后不能再变更，撤回需要二次确认。" />
        <el-radio-group v-model="reportEvent">
          <el-radio-button value="delivered">已投递</el-radio-button>
          <el-radio-button value="completed">已完成</el-radio-button>
          <el-radio-button value="failed">已失败</el-radio-button>
          <el-radio-button value="withdrawn">撤回</el-radio-button>
        </el-radio-group>
        <div v-if="reportEvent === 'delivered'" class="mt8">
          <p class="hint">投递时间（可选；不填默认记录为当前时间；不能晚于当前时间）：</p>
          <el-date-picker v-model="reportAppliedAt" type="datetime"
            placeholder="选择投递时间（可选）" />
        </div>
        <div class="mt8">
          <p class="hint">
            {{ reportEvent === 'failed'
              ? '失败原因（可选，≤512 字符，写入 failure_reason）：'
              : '备注（可选，≤2000 字符）：' }}
          </p>
          <el-input v-model="reportNote" type="textarea" :rows="3"
            :maxlength="reportEvent === 'failed' ? 512 : 2000" show-word-limit
            :placeholder="reportEvent === 'failed' ? '例如：平台提示简历不匹配' : '例如：已在某招聘平台手动投递'" />
        </div>
        <div class="actions">
          <el-button type="primary" :loading="reporting" @click="submitReport">
            {{ reportEventLabels[reportEvent] }}
          </el-button>
        </div>
        <el-alert v-if="reportNotice" class="mt8" :type="reportNotice.type" :closable="false"
          show-icon :title="reportNotice.text" />
        <p class="hint mt8">
          记录只保存到本申请；来源由服务端固定为用户自述，前端无法标记为平台验证。
        </p>
      </el-card>

      <!-- 版本审查抽屉：完整正文 + 来源 + 该版本的 Claim 引用 + 审批状态 -->
      <el-drawer v-model="versionDialogVisible" size="62%" :title="
        selectedVersion
          ? `版本 v${selectedVersion.versionNo} · ${kindLabels[selectedVersion.kind] ?? selectedVersion.kind}`
          : '版本详情'">
        <div v-loading="versionLoading">
          <el-alert v-if="versionError" type="error" :closable="false" show-icon
            title="版本详情加载失败" :description="versionError" />
          <template v-if="selectedVersion">
            <el-descriptions :column="isNarrow ? 1 : 2" border size="small">
              <el-descriptions-item label="版本号">v{{ selectedVersion.versionNo }}</el-descriptions-item>
              <el-descriptions-item label="材料类型">
                {{ kindLabels[selectedVersion.kind] ?? selectedVersion.kind }}
              </el-descriptions-item>
              <el-descriptions-item label="产生原因">
                {{ causeLabels[selectedVersion.cause] ?? selectedVersion.cause }}
              </el-descriptions-item>
              <el-descriptions-item label="生成方式">
                {{ generatorText(selectedVersion.generator) }}
              </el-descriptions-item>
              <el-descriptions-item label="创建时间">{{ formatDateTime(selectedVersion.createdAt) }}</el-descriptions-item>
              <el-descriptions-item label="内容哈希">
                <span class="mono">{{ selectedVersion.contentHash }}</span>
              </el-descriptions-item>
              <el-descriptions-item label="审批状态" :span="2">
                <el-tag size="small" :type="approvalTagType(selectedVersion)">
                  {{ approvalHint(selectedVersion) }}
                </el-tag>
                <span class="hint ml8">
                  {{ isCurrentVersion(selectedVersion)
                    ? '当前版本：可在上方审批核对区发起批准'
                    : '旧版本：只能查看，不可再发起批准' }}
                </span>
              </el-descriptions-item>
            </el-descriptions>

            <h4 class="section-title">材料正文（完整）</h4>
            <pre class="content-block">{{ selectedVersion.content || '（空正文）' }}</pre>

            <!-- E.20-A：批准前核对"这一版相对上一版改了什么"（只读） -->
            <h4 class="section-title">与上一版对比</h4>
            <el-alert v-if="diffError" type="error" :closable="false" show-icon
              title="版本对比加载失败" :description="diffError" />
            <div v-else v-loading="diffLoading">
              <el-empty v-if="versionDiff && versionDiff.base === null"
                :description="versionDiff.note ?? '没有更早的版本可对比'" />
              <template v-else-if="versionDiff">
                <el-alert
                  :type="versionDiff.contentChanged ? 'warning' : 'success'"
                  :closable="false" show-icon
                  :title="diffSummaryText(versionDiff)"
                  :description="diffDetailText(versionDiff)" />
                <div v-if="versionDiff.lines.length > 0" class="diff-block">
                  <div v-for="(line, index) in versionDiff.lines" :key="index"
                    :class="['diff-line', `diff-${line.type}`]">
                    <span class="diff-no">{{ line.baseLineNo ?? '' }}</span>
                    <span class="diff-no">{{ line.targetLineNo ?? '' }}</span>
                    <span class="diff-mark">
                      {{ line.type === 'added' ? '+' : line.type === 'removed' ? '−' : ' ' }}
                    </span>
                    <span class="diff-text">{{ line.text === '' ? '（空行）' : line.text }}</span>
                  </div>
                </div>
                <div v-if="versionDiff.referencesChanged" class="diff-refs">
                  <p class="hint">引用的事实发生了变化（对比的是两个版本各自的引用快照）：</p>
                  <el-tag v-for="claimId in versionDiff.addedClaimIds" :key="`a-${claimId}`"
                    size="small" type="success" class="diff-tag">新增 {{ claimId }}</el-tag>
                  <el-tag v-for="claimId in versionDiff.removedClaimIds" :key="`r-${claimId}`"
                    size="small" type="danger" class="diff-tag">移除 {{ claimId }}</el-tag>
                </div>
                <p v-else class="hint">
                  引用的事实集合与上一版一致（{{ versionDiff.keptClaimIds.length }} 条），
                  变化只发生在正文表述上。
                </p>
              </template>
            </div>

            <h4 class="section-title">材料核验（三态只读）</h4>
            <VerificationPanel
              v-if="applicationId !== null"
              :key="selectedVersion.id"
              :application-id="applicationId"
              :version-id="selectedVersion.id"
              :version-no="selectedVersion.versionNo"
              :kind="selectedVersion.kind"
            />

            <h4 class="section-title">事实来源（本版本的引用快照）</h4>
            <el-empty v-if="selectedRefs.length === 0"
              description="本版本没有已追溯的 Claim 引用（手动编辑/生成失败不会伪造引用）" />
            <el-table v-else :data="selectedRefs" size="small" border>
              <el-table-column prop="bulletIndex" label="条目序号" width="90" />
              <el-table-column prop="claimId" label="事实 ID" min-width="220" />
              <el-table-column label="证据" width="160">
                <template #default="{ row }">{{ row.evidenceId ?? '—（无证据锚点）' }}</template>
              </el-table-column>
              <el-table-column label="角色" width="100">
                <template #default="{ row }">
                  {{ row.role === 'primary' ? '主证据' : '辅助证据' }}
                </template>
              </el-table-column>
            </el-table>

            <!-- E15-6：把该版本自己的引用与事实层/证据层合并展示（历史版本不串用当前 Claim） -->
            <h4 class="section-title">事实 / 证据追溯（本版本自己的引用）</h4>
            <el-alert v-if="traceError" type="error" :closable="false" show-icon
              title="引用追溯加载失败" :description="traceError" />
            <div v-else v-loading="traceLoading">
              <el-empty v-if="!versionTrace || versionTrace.items.length === 0"
                description="本版本没有可追溯的 Claim 引用（手动编辑/生成失败不会伪造引用）" />
              <div v-else>
                <p class="hint">
                  版本 v{{ versionTrace.versionNo }} · {{ kindLabels[versionTrace.kind] ?? versionTrace.kind }} ·
                  {{ versionTrace.current ? '服务端当前版本' : '历史版本' }} ·
                  共 {{ versionTrace.items.length }} 条引用（读取该版本保存时的快照，不拿当前 Claim 集合替代）
                </p>
                <div v-for="entry in versionTrace.items" :key="entry.bulletIndex" class="trace-item">
                  <div class="trace-head">
                    <strong>#{{ entry.bulletIndex }} · {{ entry.role === 'primary' ? '主证据' : '辅助证据' }}</strong>
                    <span class="mono">{{ entry.claimId }}</span>
                    <el-tag v-if="entry.pendingIdentity" size="small" type="warning">
                      身份待定（不参与生成）
                    </el-tag>
                  </div>
                  <template v-if="entry.claimReadable">
                    <p class="trace-line">事实原文：{{ entry.claimText }}</p>
                    <p class="trace-line">
                      版本 v{{ entry.claimVersionNo }} ·
                      验证状态 {{ entry.verificationStatus ? (TRACE_VERIFICATION_TEXT[entry.verificationStatus] ?? entry.verificationStatus) : '—' }} ·
                      来源 {{ entry.claimSourceType ? (TRACE_SOURCE_TEXT[entry.claimSourceType] ?? entry.claimSourceType) : '—' }} ·
                      身份 {{ entry.identityStatus === 'pending_identity' ? '身份待定' : '身份已确认' }}
                    </p>
                    <el-alert v-if="entry.note" class="mt8" type="warning" :closable="false" show-icon
                      :title="entry.note" />
                    <div v-for="ev in entry.evidence" :key="ev.evidenceId" class="trace-evidence">
                      <p class="trace-line">
                        证据 <span class="mono">{{ ev.evidenceId }}</span>（{{ EVIDENCE_TYPE_TEXT[ev.evidenceType] ?? ev.evidenceType }}）
                        <el-tag v-if="ev.matchesSnapshot" size="small" type="success">与快照一致</el-tag>
                      </p>
                      <p class="trace-line">定位：{{ traceLocatorText(ev) }} · {{ traceParagraphText(ev.paragraph) }}</p>
                      <p class="trace-line">
                        简历版本 {{ ev.resumeVersionId ?? '不可用' }}
                        <template v-if="ev.statementSource"> · 陈述来源 {{ ev.statementSource }}</template>
                      </p>
                      <p class="trace-line">证据原文：{{ ev.evidenceText }}</p>
                      <el-button size="small" link type="primary" class="mt8"
                        @click="showEvidenceLocation(ev.evidenceId)">
                        查看原文定位上下文（E.13）
                      </el-button>
                      <el-alert v-if="locationErrors[ev.evidenceId]" class="mt8" type="error"
                        :closable="false" show-icon :title="locationErrors[ev.evidenceId]" />
                      <div v-if="locations[ev.evidenceId]" class="mt8">
                        <template v-if="locations[ev.evidenceId].locatable">
                          <p class="trace-line">
                            来源：{{ locations[ev.evidenceId].resumeTitle ?? '（简历名称不可用）' }} ·
                            版本 v{{ locations[ev.evidenceId].versionNo ?? '—' }} ·
                            原文共 {{ locations[ev.evidenceId].contentLength }} 字符
                          </p>
                        </template>
                        <el-alert v-else type="warning" :closable="false" show-icon
                          :title="evidenceLocationFailure(locations[ev.evidenceId].failureReason)" />
                      </div>
                    </div>
                    <p v-if="entry.evidence.length === 0 && !entry.note" class="hint">
                      该事实当前没有可展示的有效证据。
                    </p>
                  </template>
                  <el-alert v-else type="warning" :closable="false" show-icon
                    :title="entry.note ?? '引用的事实不可读'" />
                </div>
              </div>
            </div>
          </template>
        </div>
      </el-drawer>

      <!-- 面试准备弹窗（P1-4）：基于已确认事实 + 最新匹配报告，只读 -->
      <el-dialog v-model="prepVisible" width="680px" title="面试准备（基于已确认事实）">
        <div v-loading="prepLoading" style="min-height: 80px">
          <el-alert v-if="prepError" type="error" :closable="false" show-icon :title="prepError" />
          <template v-else-if="prep">
            <p class="hint">
              职位：{{ prep.jobTitle }}（{{ prep.company }}） · 匹配 #{{ prep.matchId }} ·
              判定 {{ verdictText(prep.verdict) }} · 分数 {{ prep.scoreText }} ·
              共 {{ prep.questionCount }} 题（事实支撑 {{ prep.factBasedCount }} / 差距 {{ prep.gapCount }}）
            </p>
            <el-card v-for="(item, idx) in prep.questions" :key="item.requirementId"
              shadow="never" class="prep-item">
              <div class="prep-head">
                <el-tag size="small" :type="item.kind === 'fact_based' ? 'success' : 'warning'">
                  {{ item.kind === 'fact_based' ? '事实支撑' : '差距题' }}
                </el-tag>
                <span class="prep-q">{{ idx + 1 }}. {{ item.question }}</span>
              </div>
              <p v-for="f in item.facts" :key="f.claimId ?? f.text" class="hint prep-fact">
                可用事实：{{ f.text }}<template v-if="f.claimId">（{{ f.claimId }}）</template>
              </p>
              <p class="hint">{{ item.starHint }}</p>
            </el-card>
            <p class="hint mt8">{{ prep.notice }}</p>
          </template>
        </div>
      </el-dialog>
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

.page-card {
  width: 100%;
}

.card-head {
  display: flex;
  justify-content: space-between;
  align-items: center;
}

.hint {
  margin: 0 0 8px;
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

.mb8 {
  margin-bottom: 8px;
}

.ml8 {
  margin-left: 8px;
}

.mono {
  font-family: ui-monospace, SFMono-Regular, Menlo, Consolas, monospace;
  font-size: 12px;
  word-break: break-all;
}

.section-title {
  margin: 16px 0 8px;
  font-size: 13px;
  font-weight: 600;
}

.content-block {
  margin: 0;
  padding: 12px;
  max-height: 42vh;
  overflow: auto;
  white-space: pre-wrap;
  word-break: break-word;
  font-family: ui-monospace, SFMono-Regular, Menlo, Consolas, monospace;
  font-size: 12px;
  line-height: 1.7;
  background: var(--el-fill-color-light);
  border-radius: 4px;
}

/* E.20-A：版本对比（行级差异 + 引用变化） */
.diff-block {
  margin-top: 12px;
  padding: 8px 0;
  max-height: 42vh;
  overflow: auto;
  background: var(--el-fill-color-light);
  border-radius: 4px;
  font-family: ui-monospace, SFMono-Regular, Menlo, Consolas, monospace;
  font-size: 12px;
  line-height: 1.7;
}

.diff-line {
  display: grid;
  grid-template-columns: 48px 48px 20px 1fr;
  gap: 4px;
  padding: 0 10px;
  white-space: pre-wrap;
  word-break: break-word;
}

.diff-no {
  color: var(--el-text-color-secondary);
  text-align: right;
  user-select: none;
}

.diff-mark {
  text-align: center;
  user-select: none;
}

.diff-added {
  background: var(--el-color-success-light-9);
}

.diff-added .diff-mark {
  color: var(--el-color-success);
}

.diff-removed {
  background: var(--el-color-danger-light-9);
}

.diff-removed .diff-mark {
  color: var(--el-color-danger);
}

.diff-text {
  white-space: pre-wrap;
}

.diff-refs {
  margin-top: 12px;
}

.diff-tag {
  margin: 4px 6px 0 0;
}

.trace-item {
  padding: 10px 12px;
  margin-bottom: 10px;
  border: 1px solid var(--el-border-color-lighter);
  border-radius: 4px;
}

.trace-head {
  display: flex;
  align-items: center;
  gap: 8px;
  flex-wrap: wrap;
  margin-bottom: 6px;
}

.trace-line {
  margin: 3px 0;
  font-size: 12px;
  line-height: 1.7;
  word-break: break-word;
}

.trace-evidence {
  margin-top: 8px;
  padding: 8px 10px;
  background: var(--el-fill-color-light);
  border-radius: 4px;
}

.timeline-head {
  display: flex;
  align-items: center;
  gap: 8px;
  flex-wrap: wrap;
}

.prep-item {
  margin-bottom: 10px;
}

.prep-head {
  display: flex;
  align-items: center;
  gap: 8px;
  flex-wrap: wrap;
}

.prep-q {
  font-size: 13px;
  font-weight: 500;
}

.prep-fact {
  margin: 4px 0 0;
}
</style>
