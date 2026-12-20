<script setup lang="ts">
/**
 * 匹配页面（E.4-A）。
 *
 * 事实边界：
 * - 分数、判定、证据全部来自服务端；本页面**不计算分数、不补造证据**；
 * - 503 表示"匹配服务不可用"（AI 未配置/不可达），与"不匹配"是两件事；
 * - 简历与职位都必须属于当前用户（后端校验，前端只是选择器）。
 */
import { computed, onMounted, ref } from 'vue'
import { ElMessage } from 'element-plus'

import { useRouter } from 'vue-router'
import { listResumes, listVersions, type ResumeSummary, type ResumeVersionSummary } from '../api/resumes'
import { listJobs, type JobSummary } from '../api/jobs'
import {
  createMatch,
  getMatch,
  listMatches,
  type MatchDetail,
  type MatchRequirement,
  type MatchSummary
} from '../api/matches'
import { ApiError } from '../api/errors'
import { ensureApplicationForJob } from '../api/applications'
import { formatDateTime } from '../utils/datetime'
import {
  getEvidenceLocation,
  locationFailureText,
  type EvidenceLocation
} from '../api/claims'

const router = useRouter()
const resumes = ref<ResumeSummary[]>([])
const jobs = ref<JobSummary[]>([])
const versions = ref<ResumeVersionSummary[]>([])
const history = ref<MatchSummary[]>([])

const selectedResumeId = ref<number | null>(null)
const selectedVersionId = ref<number | null>(null)
const selectedJobId = ref<number | null>(null)

const loadingOptions = ref(false)
const loadingHistory = ref(false)
const matching = ref(false)
const report = ref<MatchDetail | null>(null)
const errorMessage = ref('')
const errorKind = ref<'unavailable' | 'conflict' | 'notfound' | 'other' | ''>('')

/**
 * E.15 / E15-1：从匹配结果进入材料工作区。
 *
 * 复用 E.11 的 by-job 幂等入口（POST /applications/by-job/{jobId}）取用同一份申请，
 * 不重复创建 Application、不在前端猜测 applicationId、不自动生成材料、
 * 不因匹配分数高绕过生成准入、不自动批准或投递。
 * 简历版本由用户在材料工作区/生成流程内按既有 Claim 准入决定。
 */
const ensuringJobId = ref<number | null>(null)

async function enterMaterialsWorkspace(jobId: number, resumeVersionId?: number | null): Promise<void> {
  if (ensuringJobId.value !== null) return
  ensuringJobId.value = jobId
  try {
    // 带上本报告的简历版本：by-job 新建时直接绑定；已有未绑定申请补绑（已绑定不覆盖）
    const ensured = await ensureApplicationForJob(jobId, resumeVersionId)
    await router.push(`/applications/${ensured.applicationId}`)
  } catch (error) {
    ElMessage.error(error instanceof ApiError ? error.toDisplayText() : '进入材料工作区失败')
  } finally {
    ensuringJobId.value = null
  }
}

/**
 * E.5-E：证据定位对话框——点击匹配报告中的证据后定位原文。
 * 简历摘录：真实 resumeVersionId + 字符偏移 + 上下文高亮（不做相似文本搜索）；
 * 用户陈述：显示 Claim 追溯信息（不跳转虚构的简历位置）；
 * 定位失败：如实显示原因（版本不可用/偏移越界/内容不一致）。
 */
const evidenceDialogVisible = ref(false)
const evidenceLocation = ref<EvidenceLocation | null>(null)
const evidenceLoading = ref(false)
const evidenceError = ref<string | null>(null)

async function openEvidence(ev: { evidenceId: string | null }): Promise<void> {
  if (!ev.evidenceId) {
    evidenceError.value = '该证据没有证据 ID（旧快照），无法定位原文'
    evidenceDialogVisible.value = true
    evidenceLocation.value = null
    return
  }
  evidenceDialogVisible.value = true
  evidenceLoading.value = true
  evidenceError.value = null
  evidenceLocation.value = null
  try {
    evidenceLocation.value = await getEvidenceLocation(ev.evidenceId)
  } catch (error) {
    evidenceError.value = error instanceof ApiError ? error.toDisplayText() : '证据定位失败'
  } finally {
    evidenceLoading.value = false
  }
}

function evidenceLabel(location: EvidenceLocation): string {
  if (location.evidenceType === 'user_statement') return '用户确认陈述'
  if (location.evidenceType === 'resume_excerpt') return '简历摘录'
  return location.evidenceType
}

const verdictLabels: Record<string, string> = {
  matched: '已满足',
  partially_matched: '部分满足',
  not_matched: '不满足',
  insufficient_evidence: '证据不足',
  conflicting_evidence: '证据冲突'
}

/** 证据定位里的证实验证状态中文（与事实库口径一致）。 */
const CLAIM_STATUS_TEXT: Record<string, string> = {
  verified: '已确认',
  needs_review: '待确认',
  rejected: '已拒绝'
}

const verdictTags: Record<string, string> = {
  matched: 'success',
  partially_matched: 'warning',
  not_matched: 'danger',
  insufficient_evidence: 'info',
  conflicting_evidence: 'danger'
}

const dimensionLabels: Record<string, string> = {
  skills: '技能',
  experience: '经验',
  education: '学历',
  location: '地点',
  responsibility: '职责',
  evidence_quality: '证据覆盖'
}

const groupedRequirements = computed(() => {
  const items = report.value?.report.requirements ?? []
  return {
    matched: items.filter((item) => item.verdict === 'matched'),
    partially: items.filter((item) => item.verdict === 'partially_matched'),
    notMatched: items.filter((item) => item.verdict === 'not_matched'),
    insufficient: items.filter((item) => item.verdict === 'insufficient_evidence'),
    conflicting: items.filter((item) => item.verdict === 'conflicting_evidence')
  }
})

const requiredConflictCount = computed(
  () => groupedRequirements.value.conflicting.filter((item) => item.level === 'required').length
)

/** 非必需（preferred / unspecified）且未匹配的条目：不影响整体结论，但必须可见。 */
const nonRequiredIssues = computed(() =>
  (report.value?.report.requirements ?? []).filter(
    (item) => item.level !== 'required' && item.verdict !== 'matched'
  )
)

const selectedResume = computed(
  () => resumes.value.find((item) => item.id === selectedResumeId.value) ?? null
)

/** 该简历的"当前版本"版本号（仅用于提示，不用于自动选择）。 */
const currentVersionNo = computed(() => {
  const currentId = selectedResume.value?.currentVersionId
  if (!currentId) return null
  return versions.value.find((item) => item.id === currentId)?.versionNo ?? null
})

/** 职位标题：取不到时回退显示 #id，不伪装成真实标题。 */
function jobTitleText(row: { jobId: number; jobTitle?: string | null }): string {
  return row.jobTitle ?? `职位 #${row.jobId}`
}

/** 简历标签：标题 + 版本号；任一取不到就如实回退。 */
function resumeText(row: {
  resumeTitle?: string | null
  resumeVersionNo?: number | null
  resumeVersionId: number
}): string {
  const title = row.resumeTitle ?? `简历版本 #${row.resumeVersionId}`
  return row.resumeVersionNo === null || row.resumeVersionNo === undefined
    ? title
    : `${title} · v${row.resumeVersionNo}`
}

/** 解析状态中文（与简历管理页口径一致：pending / succeeded / failed）。 */
const parseStatusLabels: Record<string, string> = {
  pending: '待解析',
  succeeded: '解析成功',
  failed: '解析失败'
}

function parseStatusLabel(value: string): string {
  return parseStatusLabels[value] ?? value
}

/** 简历版本来源中文（与简历管理页口径一致：parse → 解析，user_edit → 人工修改）。 */
const versionSourceLabels: Record<string, string> = {
  parse: '解析',
  user_edit: '人工修改'
}

function versionSourceLabel(value: string): string {
  return versionSourceLabels[value] ?? value
}

/** 段落号：1-based，且允许缺失（E.9-R2）——缺失时如实说明，不折算成 0。 */
function paragraphText(value: number | null | undefined): string {
  return value === null || value === undefined ? '未提供段落定位（允许）' : `第 ${value} 段`
}

/** 事实来源类型文案（与事实库口径一致）。 */
function claimSourceLabel(value: string | null): string {
  if (value === 'resume_parsed') return '简历解析'
  if (value === 'ai_extracted') return 'AI 抽取'
  if (value === 'user_provided') return '本人陈述'
  return value ?? ''
}

const readyToMatch = computed(
  () =>
    selectedResumeId.value !== null &&
    selectedVersionId.value !== null &&
    selectedJobId.value !== null &&
    !matching.value
)

/** 匹配引导：根据真实数据状态说明"缺什么"，能跳转的给跳转目标。 */
const matchGuide = computed(() => {
  if (loadingOptions.value) return null
  if (resumes.value.length === 0)
    return { text: '还没有简历：先上传并解析一份，才能选版本参与匹配。', action: '去上传简历', path: '/resumes' }
  if (jobs.value.length === 0)
    return { text: '还没有职位：先添加职位并粘贴完整 JD。', action: '去添加职位', path: '/jobs' }
  if (!selectedResumeId.value || !selectedVersionId.value)
    return { text: '选择一份简历及其版本，即可开始匹配。', action: null, path: null }
  if (!selectedJobId.value)
    return { text: '再选择一个职位，即可开始匹配。', action: null, path: null }
  return { text: '已就绪，点击「开始匹配」生成报告。', action: null, path: null }
})

function dismissError(): void {
  errorKind.value = ''
  errorMessage.value = ''
}

/**
 * 取服务端给出的用户可读说明；只有泛化文案时回落到中性描述。
 * 不猜测具体原因（未配置 / 不可达 / 鉴权失败由服务端分别说明）。
 */
function serviceMessage(error: ApiError): string {
  const raw = (error.message ?? '').trim().replace(/。$/, '')
  if (raw === '' || raw === '请求失败' || raw === '服务暂时不可用，请稍后重试') {
    return '匹配服务暂不可用（AI 能力未就绪或服务不可达）'
  }
  return raw
}

function describeError(error: unknown): void {
  report.value = null
  if (error instanceof ApiError) {
    if (error.httpStatus === 503) {
      errorKind.value = 'unavailable'
      /**
       * E.4-A-FIX：503 有三种原因（未启用提取能力 / AI 服务不可达 / 内部鉴权失败），
       * 服务端已经给出各自的说明。这里优先展示服务端消息，
       * 不能把"没配模型"一律说成"内部密钥错误"——那会把排查方向带偏。
       */
      errorMessage.value = `${serviceMessage(error)}。这不是"不匹配"，也不是你的输入有问题。`
      return
    }
    if (error.httpStatus === 409) {
      errorKind.value = 'conflict'
      errorMessage.value = '该职位与这份简历版本已经生成过匹配结果，请在下方历史中查看。'
      return
    }
    if (error.httpStatus === 404) {
      errorKind.value = 'notfound'
      errorMessage.value = '简历、版本或职位不存在（或不属于当前账号）。'
      return
    }
  }
  errorKind.value = 'other'
  errorMessage.value = error instanceof Error ? error.message : '匹配失败，请稍后重试。'
}

async function loadOptions(): Promise<void> {
  loadingOptions.value = true
  try {
    const [resumeList, jobPage] = await Promise.all([
      listResumes(),
      listJobs({ page: 1, pageSize: 100, sort: 'createdAt,desc' })
    ])
    resumes.value = resumeList
    jobs.value = jobPage.items
  } catch (error) {
    errorKind.value = 'other'
    errorMessage.value = error instanceof Error ? error.message : '加载简历/职位失败'
  } finally {
    loadingOptions.value = false
  }
}

async function loadHistory(): Promise<void> {
  loadingHistory.value = true
  try {
    const page = await listMatches({ page: 1, pageSize: 20 })
    history.value = page.items
  } catch (error) {
    if (error instanceof ApiError && error.httpStatus === 503) {
      errorKind.value = 'unavailable'
      errorMessage.value = `${serviceMessage(error)}（匹配历史无法加载）`
    }
  } finally {
    loadingHistory.value = false
  }
}

/**
 * 选择简历：加载其全部版本，但**不替用户选中任何版本**（E14-1 硬要求）。
 *
 * 页面只提示"该简历的当前版本是 vN"，实际选择必须由用户自己点。
 * 曾经的实现会自动选 versionNo 最大的版本，那等于替用户决定了"用哪份简历内容去匹配"，
 * 用户可能根本没意识到自己匹配的是旧版或新版。
 */
async function onResumeChange(resumeId: number | null): Promise<void> {
  selectedVersionId.value = null
  versions.value = []
  report.value = null
  if (resumeId === null) {
    return
  }
  try {
    const list = await listVersions(resumeId)
    versions.value = list
  } catch (error) {
    errorKind.value = 'other'
    errorMessage.value = error instanceof Error ? error.message : '加载简历版本失败'
  }
}

async function submitMatch(): Promise<void> {
  if (!readyToMatch.value) {
    return
  }
  matching.value = true
  errorMessage.value = ''
  errorKind.value = ''
  report.value = null
  try {
    report.value = await createMatch({
      resumeId: selectedResumeId.value as number,
      resumeVersionId: selectedVersionId.value as number,
      jobId: selectedJobId.value as number
    })
    ElMessage.success('已生成匹配报告')
    await loadHistory()
  } catch (error) {
    describeError(error)
  } finally {
    matching.value = false
  }
}

async function openHistory(item: MatchSummary): Promise<void> {
  errorMessage.value = ''
  errorKind.value = ''
  try {
    report.value = await getMatch(item.id)
  } catch (error) {
    describeError(error)
  }
}

function percent(value: number | null): string {
  return value === null ? '—' : `${Math.round(value * 1000) / 10}%`
}

function categoryLabel(category: string): string {
  const map: Record<string, string> = {
    skill: '技能',
    experience: '经验',
    education: '学历',
    location: '地点',
    responsibility: '职责',
    other: '其他'
  }
  return map[category] ?? category
}

function levelLabel(level: string): string {
  const map: Record<string, string> = {
    required: '必需',
    preferred: '优先',
    unspecified: '未声明'
  }
  return map[level] ?? level
}

function requirementRowClass(item: MatchRequirement): string {
  return `req-row req-${item.verdict}`
}

onMounted(async () => {
  await loadOptions()
  await loadHistory()
})
</script>

<template>
  <section class="matches-page page">
    <header class="page-head">
      <div>
        <h1 class="page-title">简历 × 职位匹配</h1>
        <p class="page-sub">
          选择你的一份简历版本和一个职位，生成<strong>可解释</strong>的匹配报告：
          每条结论都带判定依据与简历原文证据，证据不足会单独标出。
        </p>
      </div>
    </header>

    <el-alert
      v-if="errorMessage"
      :title="errorMessage"
      :type="errorKind === 'unavailable' ? 'warning' : 'error'"
      :closable="false"
      show-icon
      class="block"
    >
      <!-- E.5-B：冲突/重复场景不引导重复提交，而是引导去历史列表 -->
      <template v-if="errorKind === 'conflict' || errorKind === 'notfound'" #default>
        <span class="subtle small">
          请勿重复点击"开始匹配"——同一组合只会有一份报告；历史记录在下方，可直接查看。
        </span>
        <el-button size="small" class="retry-btn" @click="dismissError">我知道了</el-button>
      </template>
    </el-alert>

    <el-card class="block" shadow="never">
      <template #header><span class="card-title">发起匹配</span></template>
      <el-form label-width="96px" :disabled="matching">
        <el-form-item label="简历">
          <el-select
            v-model="selectedResumeId"
            placeholder="选择简历"
            :loading="loadingOptions"
            class="wide"
            @change="onResumeChange"
          >
            <el-option
              v-for="item in resumes"
              :key="item.id"
              :label="`${item.title}（${parseStatusLabel(item.parseStatus)}）`"
              :value="item.id"
            />
          </el-select>
          <span v-if="!loadingOptions && resumes.length === 0" class="hint">
            还没有简历，请先在「简历管理」上传并解析成功。
          </span>
        </el-form-item>

        <el-form-item label="简历版本">
          <el-select
            v-model="selectedVersionId"
            placeholder="选择版本"
            class="wide"
            :disabled="!selectedResumeId || versions.length === 0"
          >
            <el-option
              v-for="item in versions"
              :key="item.id"
              :label="`v${item.versionNo}（${versionSourceLabel(item.source)}）`"
              :value="item.id"
            />
          </el-select>
          <span class="hint">
            匹配只依据所选版本的原文，之后修改简历不影响本报告。
            <template v-if="currentVersionNo !== null">
              该简历的当前版本是 <strong>v{{ currentVersionNo }}</strong>，请自行确认要使用哪个版本
              ——系统不会替你选。
            </template>
            <template v-else-if="selectedResumeId !== null && versions.length > 0">
              该简历没有"当前版本"标记，请按版本号自行选择。
            </template>
          </span>
        </el-form-item>

        <el-form-item label="职位">
          <el-select v-model="selectedJobId" placeholder="选择职位" class="wide">
            <el-option
              v-for="item in jobs"
              :key="item.id"
              :label="`${item.title} · ${item.company}${item.location ? ' · ' + item.location : ''}`"
              :value="item.id"
            />
          </el-select>
          <span v-if="!loadingOptions && jobs.length === 0" class="hint">
            还没有职位，请先在「职位管理」添加并粘贴完整 JD。
          </span>
        </el-form-item>

        <el-form-item>
          <div v-if="matchGuide" class="match-guide">
            <span>{{ matchGuide.text }}</span>
            <el-button v-if="matchGuide.path" link type="primary" size="small"
              @click="router.push(matchGuide.path)">{{ matchGuide.action }} →</el-button>
          </div>
          <el-button type="primary" :loading="matching" :disabled="!readyToMatch" @click="submitMatch">
            {{ matching ? '匹配中…' : '开始匹配' }}
          </el-button>
          <span class="hint inline">分数来自服务端的确定性规则，不是大模型评分。</span>
        </el-form-item>
      </el-form>
    </el-card>

    <!-- 报告 -->
    <el-card v-if="report" class="block" shadow="never">
      <template #header>
        <div class="card-head">
          <span class="card-title">匹配报告 #{{ report.id }}</span>
          <el-tag :type="verdictTags[report.report.overallVerdict] ?? 'info'" effect="dark">
            {{ verdictLabels[report.report.overallVerdict] ?? report.report.overallVerdict }}
          </el-tag>
        </div>
      </template>

      <p class="match-targets">
        职位：<strong>{{ jobTitleText(report) }}</strong>
        · 简历：<strong>{{ report.resumeTitle ?? '简历版本 #' + report.resumeVersionId }}</strong>
        （v{{ report.report.resumeVersionNo }}）
        · 生成时间 {{ formatDateTime(report.createdAt) }}
      </p>

      <div class="score-row">
        <div class="score-big">
          <template v-if="report.report.scoreTotal === null">
            <span class="score-value score-na">无法计算</span>
            <p class="subtle small">没有任何要求得到可评估的证据，系统不会给 0 分或 100 分。</p>
          </template>
          <template v-else>
            <span class="score-value">{{ report.report.scoreTotal.toFixed(1) }}</span>
            <span class="score-unit">/ 100（仅就已评估的 {{ report.report.summary.evaluatedRequirements }} 条）</span>
          </template>
        </div>
        <div class="score-meta">
          <p>
            证据覆盖率 <strong>{{ percent(report.report.coverage) }}</strong>
            （{{ report.report.summary.evaluatedRequirements }} / {{ report.report.summary.totalRequirements }} 条要求有可评估证据）
            —— 证据不足不进入评分分母，也不代表你不具备该能力。
          </p>
          <div class="stat-grid">
            <span class="stat stat-ok">匹配 {{ report.report.summary.matchedCount }}</span>
            <span class="stat stat-partial">部分 {{ report.report.summary.partiallyMatchedCount }}</span>
            <span class="stat stat-bad">不满足 {{ report.report.summary.notMatchedCount }}</span>
            <span class="stat stat-gap">证据不足 {{ report.report.summary.insufficientEvidenceCount }}</span>
            <span class="stat stat-conflict">证据冲突 {{ report.report.summary.conflictingEvidenceCount }}</span>
            <span class="stat">必需项满足 {{ report.report.summary.requiredSatisfiedCount }} / {{ report.report.summary.requiredCount }}</span>
          </div>
          <p class="subtle small">
            证据冲突表示简历对同一能力有相互矛盾的表述；系统不会替你认定哪一条为真。
          </p>
          <p class="subtle small">
            证据来源：简历原文（未经 Claim 核验）；依据简历 v{{ report.report.resumeVersionNo }}；算法 {{ report.report.modelVersion }}；
            权重 {{ report.report.weightConfigVersion }}；证据来源 {{ report.report.evidenceSource }}。
            <el-button link type="primary" size="small"
              :loading="ensuringJobId === report.jobId"
              @click="enterMaterialsWorkspace(report.jobId, report.resumeVersionId)">
              进入该职位的材料工作区
            </el-button>
            <span class="subtle small">
              （复用 by-job 幂等入口取用申请；材料需在详情内主动生成，不自动批准或投递）
            </span>
          </p>
          <p class="subtle small">
            职位快照：{{ formatDateTime(report.report.jobUpdatedAt) }}
            <template v-if="report.report.jdTextHash">
              （JD 摘要 {{ report.report.jdTextHash.slice(0, 12) }}…）
            </template>
          </p>
        </div>
      </div>

      <el-alert
        v-if="groupedRequirements.conflicting.length"
        class="conflict-alert"
        type="warning"
        :closable="false"
        show-icon
        :title="`存在 ${groupedRequirements.conflicting.length} 条证据冲突（其中必需项 ${requiredConflictCount} 条），需要人工确认`"
      >
        <p>
          整体结论只是<strong>一个词</strong>：即使它显示"不满足"，冲突项也完整保留在下方"证据冲突"分组与计数中。
          简历对同一能力有相反表述时，系统不会替你认定哪一条为真。
        </p>
      </el-alert>

      <p v-if="nonRequiredIssues.length" class="subtle small non-required-note">
        另有 {{ nonRequiredIssues.length }} 条<b>非必需</b>要求未完全满足或证据不足
        —— 它们不决定整体结论，但不会被隐藏，明细见下方分组。
      </p>

      <el-table :data="report.report.dimensions" size="small" class="block">
        <el-table-column label="维度" width="120">
          <template #default="{ row }">{{ dimensionLabels[row.dimension] ?? row.dimension }}</template>
        </el-table-column>
        <el-table-column label="得分" width="90">
          <template #default="{ row }">
            <span v-if="row.score === null" class="subtle">无已评级项</span>
            <span v-else>{{ percent(row.score) }}</span>
          </template>
        </el-table-column>
        <el-table-column label="权重" width="80">
          <template #default="{ row }">{{ percent(row.weight) }}</template>
        </el-table-column>
        <el-table-column label="已评级 / 总数" width="130">
          <template #default="{ row }">{{ row.ratedCount }} / {{ row.totalCount }}</template>
        </el-table-column>
        <el-table-column label="满足 / 部分 / 不满足" width="170">
          <template #default="{ row }">
            {{ row.matched }} / {{ row.partiallyMatched }} / {{ row.notMatched }}
          </template>
        </el-table-column>
        <el-table-column label="证据缺口" width="110">
          <template #default="{ row }">{{ row.evidenceGapCount }}</template>
        </el-table-column>
      </el-table>

      <el-divider content-position="left">逐条判定</el-divider>

      <div v-for="(items, group) in groupedRequirements" :key="group" class="req-group">
        <h3 v-if="items.length" class="group-title">
          {{
            group === 'matched'
              ? '已满足'
              : group === 'partially'
                ? '部分满足'
                : group === 'notMatched'
                  ? '不满足（有明确相反证据）'
                  : group === 'insufficient'
                    ? '证据不足（不代表不具备）'
                    : '证据冲突（需人工确认）'
          }}
          <span class="count">（{{ items.length }}）</span>
        </h3>
        <div v-for="item in items" :key="item.requirementId" :class="requirementRowClass(item)">
          <div class="req-head">
            <el-tag size="small" :type="verdictTags[item.verdict] ?? 'info'">
              {{ verdictLabels[item.verdict] ?? item.verdict }}
            </el-tag>
            <el-tag size="small" type="info" effect="plain">
              {{ categoryLabel(item.category) }} / {{ levelLabel(item.level) }}
            </el-tag>
            <span class="req-text">{{ item.rawText }}</span>
          </div>
          <p class="req-explain">{{ item.explanation }}</p>
          <div v-if="item.evidence.length" class="evidence">
            <p class="evidence-title">证据（点击定位原文 / 查看追溯；历史快照原样展示）：</p>
            <ul>
              <li v-for="(ev, index) in item.evidence" :key="index">
                <code>{{ ev.text }}</code>
                <span v-if="ev.startOffset !== null" class="subtle small">
                  （简历字符 {{ ev.startOffset }}–{{ ev.endOffset }}）
                </span>
                <span v-else-if="ev.claimId" class="subtle small">
                  （你的确认陈述 · {{ ev.claimId }}）
                </span>
                <span v-if="ev.claimId" class="subtle small claim-trace">
                  事实 {{ ev.claimId }}
                  <template v-if="ev.claimVersionNo !== null">· v{{ ev.claimVersionNo }}</template>
                  <template v-if="ev.verificationStatus">
                    · {{ CLAIM_STATUS_TEXT[ev.verificationStatus] ?? ev.verificationStatus }}
                  </template>
                  <template v-if="ev.claimSourceType">· {{ claimSourceLabel(ev.claimSourceType) }}</template>
                  <template v-if="ev.evidenceId">· 证据 {{ ev.evidenceId }}</template>
                </span>
                <el-button
                  v-if="ev.evidenceId"
                  link
                  type="primary"
                  size="small"
                  @click="openEvidence(ev)">
                  定位
                </el-button>
              </li>
            </ul>
          </div>
          <p v-else class="subtle small">没有可用于支撑的简历原文证据。</p>
        </div>
      </div>

      <el-divider content-position="left">缺口</el-divider>
      <ul class="plain-list">
        <li v-for="(gap, index) in report.report.gaps" :key="index">{{ gap }}</li>
        <li v-if="report.report.gaps.length === 0" class="subtle">未发现缺口。</li>
      </ul>

      <el-divider content-position="left">建议</el-divider>
      <ul class="plain-list">
        <li v-for="(tip, index) in report.report.recommendations" :key="index">{{ tip }}</li>
      </ul>
    </el-card>

    <!-- 历史 -->
    <el-card class="block" shadow="never">
      <template #header><span class="card-title">匹配历史</span></template>
      <el-table v-if="history.length > 0 || loadingHistory" v-loading="loadingHistory"
        :data="history" size="small">
        <el-table-column prop="id" label="#" width="66" />
        <el-table-column label="职位" min-width="150">
          <template #default="{ row }">{{ jobTitleText(row) }}</template>
        </el-table-column>
        <el-table-column label="简历 / 版本" min-width="180">
          <template #default="{ row }">{{ resumeText(row) }}</template>
        </el-table-column>
        <el-table-column label="总分" width="110">
          <template #default="{ row }">
            <span v-if="row.scoreTotal === null" class="subtle">无法计算</span>
            <span v-else>{{ row.scoreTotal.toFixed(1) }}</span>
          </template>
        </el-table-column>
        <el-table-column label="结论" width="130">
          <template #default="{ row }">
            <el-tag size="small" :type="verdictTags[row.verdict] ?? 'info'">
              {{ verdictLabels[row.verdict] ?? row.verdict }}
            </el-tag>
          </template>
        </el-table-column>
        <el-table-column prop="createdAt" label="创建时间" min-width="180">
          <template #default="{ row }">{{ formatDateTime(row.createdAt) }}</template>
        </el-table-column>
        <el-table-column label="操作" width="110">
          <template #default="{ row }">
            <el-button link type="primary" @click="openHistory(row)">查看</el-button>
          </template>
        </el-table-column>
      </el-table>
      <p v-else-if="!loadingHistory" class="subtle small">
        还没有匹配记录。
      </p>
    </el-card>

    <!-- E.5-E：证据定位对话框 -->
    <el-dialog v-model="evidenceDialogVisible" title="证据定位" width="680px" top="8vh">
      <div v-loading="evidenceLoading">
        <el-alert v-if="evidenceError" type="error" :closable="false" show-icon :title="evidenceError" />
        <template v-if="evidenceLocation">
          <p class="ev-meta">
            <el-tag size="small" type="info" effect="plain">{{ evidenceLabel(evidenceLocation) }}</el-tag>
            <span>证据 {{ evidenceLocation.evidenceId }}</span>
            <span v-if="evidenceLocation.claimId">· 事实 {{ evidenceLocation.claimId }}</span>
            <span v-if="evidenceLocation.verificationStatus">
              · 状态 {{ evidenceLocation.verificationStatus }}
            </span>
          </p>
          <blockquote class="ev-quote">{{ evidenceLocation.evidenceText }}</blockquote>

          <!-- 简历摘录：定位成功 -->
          <template v-if="evidenceLocation.locatable">
            <p class="ev-meta">
              简历「{{ evidenceLocation.resumeTitle }}」版本 v{{ evidenceLocation.versionNo }}
              （版本 #{{ evidenceLocation.resumeVersionId }}）·
              {{ paragraphText(evidenceLocation.locator?.paragraph) }} ·
              字符 {{ evidenceLocation.locator?.charStart }}–{{ evidenceLocation.locator?.charEnd }}
              <template v-if="evidenceLocation.locator?.page !== null && evidenceLocation.locator?.page !== undefined">
                · 第 {{ evidenceLocation.locator?.page }} 页
              </template>
              <template v-else>· 无页码（文本无页边界）</template>
            </p>
            <div class="ev-context">
              <span class="ev-dim">{{ evidenceLocation.contextText?.slice(0, evidenceLocation.excerptStartInContext) }}</span><mark class="ev-mark">{{ evidenceLocation.contextText?.slice(evidenceLocation.excerptStartInContext, evidenceLocation.excerptEndInContext) }}</mark><span class="ev-dim">{{ evidenceLocation.contextText?.slice(evidenceLocation.excerptEndInContext) }}</span>
            </div>
          </template>

          <!-- 用户陈述：Claim 追溯，不跳转虚构简历位置 -->
          <template v-else-if="evidenceLocation.failureReason === 'user_statement'">
            <el-alert type="info" :closable="false" show-icon
              title="用户确认陈述：没有简历原文锚点"
              :description="'来源：你在事实库中确认的陈述（' + (evidenceLocation.statementSource ?? '—') + '）。原始陈述见上方引用；如需查看版本链与确认记录，请在事实库中打开事实 ' + (evidenceLocation.claimId ?? '') + '。'" />
          </template>

          <!-- 定位失败：如实显示原因 -->
          <el-alert v-else type="warning" :closable="false" show-icon
            :title="locationFailureText(evidenceLocation.failureReason ?? '')"
            :description="'证据文本与定位来自历史快照，系统不会用当前内容猜测或替换。'" />
        </template>
      </div>
    </el-dialog>
  </section>
</template>

<style scoped>
.matches-page {
  width: 100%;
}

.match-guide {
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: 8px;
  width: 100%;
  padding: 10px 14px;
  margin-bottom: 12px;
  border-radius: 10px;
  background: var(--jp-primary-soft);
  color: var(--jp-text);
  font-size: 13px;
}

.page-head h1 {
  margin: 0 0 6px;
  font-size: 20px;
}

.subtle {
  color: var(--el-text-color-secondary);
}

.small {
  font-size: 12px;
}

.block {
  margin-bottom: 16px;
}

.card-title {
  font-weight: 600;
}

.card-head {
  display: flex;
  align-items: center;
  justify-content: space-between;
}

.wide {
  width: 360px;
}

.hint {
  margin-left: 12px;
  font-size: 12px;
  color: var(--el-text-color-secondary);
}

.hint.inline {
  margin-left: 12px;
}

.score-row {
  display: flex;
  gap: 28px;
  align-items: flex-start;
  margin-bottom: 12px;
}

.score-big {
  min-width: 150px;
}

.score-value {
  font-size: 44px;
  font-weight: 700;
  line-height: 1;
}

.score-unit {
  margin-left: 6px;
  color: var(--el-text-color-secondary);
  font-size: 12px;
}

.score-na {
  font-size: 24px;
  color: var(--el-text-color-secondary);
}

.conflict-alert {
  margin-bottom: 12px;
}

.conflict-alert p {
  margin: 4px 0 0;
  font-size: 12px;
  line-height: 1.6;
}

.non-required-note {
  margin: 0 0 12px;
}

.stat-grid {
  display: flex;
  flex-wrap: wrap;
  gap: 8px;
  margin: 6px 0 8px;
}

.stat {
  font-size: 12px;
  padding: 2px 8px;
  border-radius: 10px;
  background: var(--el-fill-color-light);
  color: var(--el-text-color-regular);
}

.stat-ok {
  background: var(--el-color-success-light-9);
  color: var(--el-color-success);
}

.stat-partial {
  background: var(--el-color-warning-light-9);
  color: var(--el-color-warning);
}

.stat-bad,
.stat-conflict {
  background: var(--el-color-danger-light-9);
  color: var(--el-color-danger);
}

.stat-gap {
  background: var(--el-color-info-light-9);
  color: var(--el-color-info);
}

.score-meta p {
  margin: 0 0 6px;
}

.req-group {
  margin-bottom: 12px;
}

.group-title {
  margin: 12px 0 8px;
  font-size: 14px;
}

.count {
  color: var(--el-text-color-secondary);
  font-weight: 400;
}

.req-row {
  border-left: 3px solid var(--el-border-color);
  padding: 8px 12px;
  margin-bottom: 8px;
  background: var(--el-fill-color-lighter);
  border-radius: 4px;
}

.req-matched {
  border-left-color: var(--el-color-success);
}

.req-partially_matched {
  border-left-color: var(--el-color-warning);
}

.req-not_matched,
.req-conflicting_evidence {
  border-left-color: var(--el-color-danger);
}

.req-insufficient_evidence {
  border-left-color: var(--el-color-info);
}

.req-head {
  display: flex;
  align-items: center;
  gap: 8px;
  flex-wrap: wrap;
}

.req-text {
  font-weight: 600;
}

.match-targets {
  margin: 0 0 10px;
  font-size: 13px;
  color: var(--el-text-color-regular);
}

.claim-trace {
  margin-left: 6px;
}

.req-explain {
  margin: 6px 0 4px;
  font-size: 13px;
}

.evidence-title {
  margin: 4px 0;
  font-size: 12px;
  color: var(--el-text-color-secondary);
}

.evidence ul {
  margin: 0;
  padding-left: 18px;
}

.evidence li {
  margin-bottom: 4px;
}

.evidence code {
  background: var(--el-fill-color);
  padding: 1px 4px;
  border-radius: 3px;
  font-size: 12px;
}

.ev-meta {
  margin: 4px 0;
  font-size: 12px;
  color: var(--el-text-color-secondary);
}

.ev-quote {
  margin: 8px 0;
  padding: 8px 12px;
  border-left: 3px solid var(--el-color-primary);
  background: var(--el-fill-color-lighter);
  font-size: 14px;
  line-height: 1.6;
  white-space: pre-wrap;
}

.ev-context {
  margin-top: 8px;
  padding: 10px 12px;
  border: 1px solid var(--el-border-color-lighter);
  border-radius: 6px;
  font-size: 13px;
  line-height: 1.8;
  white-space: pre-wrap;
  word-break: break-all;
}

.ev-dim {
  color: var(--el-text-color-secondary);
}

.ev-mark {
  background: var(--el-color-warning-light-7);
  color: var(--el-text-color-primary);
  padding: 1px 2px;
  border-radius: 3px;
}

.plain-list {
  margin: 0;
  padding-left: 18px;
  font-size: 13px;
}

.plain-list li {
  margin-bottom: 4px;
  line-height: 1.7;
}
</style>
