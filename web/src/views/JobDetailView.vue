<script setup lang="ts">
import { computed, onMounted, ref } from 'vue'
import { useRoute, useRouter } from 'vue-router'

import { ApiError } from '../api/errors'
import { getAccessToken, refreshSession } from '../api/auth'
import { useAuthStore } from '../stores/auth'
import { getJob, type JobDetail } from '../api/jobs'
import {
  getMatch,
  listMatches,
  type MatchDetail,
  type MatchRequirement
} from '../api/matches'
import { ensureApplicationForJob } from '../api/applications'
import { useIsNarrow } from '../composables/useIsNarrow'

/**
 * 职位详情与匹配结果（E.11 / E11-4、E11-5）。
 *
 * 真实链路：
 * - 职位：`GET /jobs/{jobId}`（含原始 JD 与字段来源，字段来源只展示不推断）；
 * - 匹配：`GET /matches?jobId=` 取最近一条 → `GET /matches/{id}` 取完整报告；
 * - 材料：`POST /applications/by-job/{jobId}` 幂等取用申请 → 跳转既有材料审查页。
 *
 * 诚实边界：
 * - 匹配判定与服务端分数**原样展示**，前端不重算、不改写；
 * - insufficient_evidence（证据不足）与 not_matched（明确不具备）分开呈现，不合并；
 * - 未确认事实不会被标成"已确认"——证据块只展示服务端给的 claim/evidence 与原文；
 * - "生成材料"只创建/复用申请并跳转，**不生成、不批准、不投递**。
 */

const auth = useAuthStore()
const route = useRoute()
const router = useRouter()
/** 窄屏时 el-descriptions 降为单列，避免标签被挤成竖排。 */
const isNarrow = useIsNarrow()

type PageState = 'loading' | 'ready' | 'unauthenticated' | 'notfound' | 'error'
const pageState = ref<PageState>('loading')
const pageError = ref<string | null>(null)

const job = ref<JobDetail | null>(null)
const matchDetail = ref<MatchDetail | null>(null)
const matchError = ref<string | null>(null)
const matchLoading = ref(false)
const matchEmpty = ref(false)

const linking = ref(false)
const linkNotice = ref<{ type: 'success' | 'error' | 'warning'; text: string } | null>(null)

const jobId = computed(() => {
  const raw = route.params.jobId
  return typeof raw === 'string' && /^\d+$/.test(raw) ? Number(raw) : null
})

const VERDICT_LABELS: Record<string, string> = {
  matched: '匹配',
  partially_matched: '部分匹配',
  not_matched: '不匹配',
  insufficient_evidence: '证据不足',
  conflicting_evidence: '证据冲突'
}

const VERDICT_TAG_TYPES: Record<string, 'success' | 'warning' | 'danger' | 'info'> = {
  matched: 'success',
  partially_matched: 'warning',
  not_matched: 'danger',
  insufficient_evidence: 'info',
  conflicting_evidence: 'danger'
}

/** 五类判定分组（顺序固定，且"证据不足"不与"不匹配"合并）。 */
const VERDICT_GROUPS = [
  { key: 'matched', label: '已匹配要求', hint: '有充分证据支持满足' },
  { key: 'partially_matched', label: '部分匹配要求', hint: '只满足要求的一部分' },
  { key: 'not_matched', label: '未匹配要求', hint: '存在明确的相反证据' },
  { key: 'insufficient_evidence', label: '证据不足', hint: '简历中没有可用证据，不等于不具备' },
  { key: 'conflicting_evidence', label: '证据冲突', hint: '简历内部对同一要求相互矛盾' }
] as const

const groupedRequirements = computed(() => {
  const requirements = matchDetail.value?.report.requirements ?? []
  return VERDICT_GROUPS.map((group) => ({
    ...group,
    items: requirements.filter((item) => item.verdict === group.key)
  })).filter((group) => group.items.length > 0)
})

function verdictLabel(value: string | null | undefined): string {
  if (!value) return '—'
  return VERDICT_LABELS[value] ?? value
}

function verdictTagType(value: string | null | undefined): 'success' | 'warning' | 'danger' | 'info' {
  if (!value) return 'info'
  return VERDICT_TAG_TYPES[value] ?? 'info'
}

/** 职位生命周期状态中文标签（与职位管理页口径一致）。 */
const JOB_STATUS_LABELS: Record<string, string> = {
  active: '进行中',
  closed: '已关闭',
  unknown: '未知'
}

const JOB_STATUS_TAG_TYPES: Record<string, 'success' | 'info' | 'warning'> = {
  active: 'success',
  closed: 'info',
  unknown: 'warning'
}

/** 字段来源里的英文字段名 → 中文列名。 */
const PROVENANCE_FIELD_LABELS: Record<string, string> = {
  title: '职位名称',
  company: '公司',
  location: '工作地点',
  salary_text: '薪资',
  jd_text: '职位描述',
  source_platform: '来源平台',
  source_url: '原始链接',
  lifecycle_status: '状态'
}

/** 来源类型中文标签（与职位管理页口径一致：user_edit → 用户输入）。 */
const SOURCE_TYPE_LABELS: Record<string, string> = {
  user_edit: '用户输入',
  platform: '平台',
  ai_inferred: 'AI 推断'
}

function jobStatusLabel(value: string | null | undefined): string {
  if (!value) return '—'
  return JOB_STATUS_LABELS[value] ?? value
}

function jobStatusTagType(value: string | null | undefined): 'success' | 'info' | 'warning' {
  if (!value) return 'info'
  return JOB_STATUS_TAG_TYPES[value] ?? 'info'
}

function fieldLabel(field: string | null | undefined): string {
  if (!field) return '—'
  return PROVENANCE_FIELD_LABELS[field] ?? field
}

function sourceTypeLabel(sourceType: string | null | undefined): string {
  if (!sourceType) return '—'
  return SOURCE_TYPE_LABELS[sourceType] ?? sourceType
}

/** manual 是来源平台的默认占位，显示为「手动录入」；其它自由输入原样展示。 */
function sourceText(value: string | null | undefined): string {
  if (!value) return '—'
  return value === 'manual' ? '手动录入' : value
}

/** 与匹配页一致的类别 / 级别中文映射。 */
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

/** ISO 时间 → 本地可读时间；空值回退为 —，非法值原样返回。 */
function formatTime(value: string | null | undefined): string {
  if (!value) return '—'
  const date = new Date(value)
  return Number.isNaN(date.getTime()) ? value : date.toLocaleString()
}

function requirementEvidence(item: MatchRequirement): string {
  if (item.evidence.length === 0) return '无证据片段'
  return item.evidence
    .map((row) => {
      const trace = [row.claimId ? `事实 ${row.claimId}` : null, row.evidenceId ? `证据 ${row.evidenceId}` : null]
        .filter((part): part is string => part !== null)
        .join(' / ')
      return trace.length > 0 ? `${row.text}（${trace}）` : row.text
    })
    .join('；')
}

async function loadMatch(id: number): Promise<void> {
  matchLoading.value = true
  matchError.value = null
  matchEmpty.value = false
  matchDetail.value = null
  try {
    const page = await listMatches({ page: 1, pageSize: 1, jobId: id })
    if (page.items.length === 0) {
      matchEmpty.value = true
      return
    }
    matchDetail.value = await getMatch(page.items[0].id)
  } catch (error) {
    // 503 = 匹配服务不可用：不得当成"不匹配"展示
    matchError.value = error instanceof ApiError ? error.toDisplayText() : '匹配结果加载失败'
  } finally {
    matchLoading.value = false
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
    if (jobId.value === null) {
      pageState.value = 'notfound'
      return
    }
    job.value = await getJob(jobId.value)
    pageState.value = 'ready'
    await loadMatch(jobId.value)
  } catch (error) {
    if (error instanceof ApiError && error.httpStatus === 404) {
      pageState.value = 'notfound'
      return
    }
    pageState.value = 'error'
    pageError.value = error instanceof ApiError ? error.toDisplayText() : '职位详情加载失败'
  }
})

/** E11-5：为当前职位取用申请并进入既有材料审查页（不自动生成/批准/投递）。 */
async function startMaterialFlow(): Promise<void> {
  if (jobId.value === null || linking.value) return
  linking.value = true
  linkNotice.value = null
  try {
    // 有最近匹配时带上其简历版本，让 by-job 新建/补绑简历版本（没有匹配则仅取用申请）
    const ensured = await ensureApplicationForJob(
      jobId.value, matchDetail.value?.resumeVersionId ?? null)
    linkNotice.value = {
      type: 'success',
      text: ensured.created
        ? '已为该职位创建申请记录，正在进入材料生成与审查页…'
        : '该职位已有申请记录，正在进入材料生成与审查页…'
    }
    await router.push(`/applications/${ensured.applicationId}`)
  } catch (error) {
    linkNotice.value = {
      type: 'error',
      text: error instanceof ApiError ? error.toDisplayText() : '进入材料流程失败，请稍后重试'
    }
  } finally {
    linking.value = false
  }
}
</script>

<template>
  <section class="page">
    <header class="page-head">
      <el-button link type="primary" @click="router.push('/jobs')">← 返回职位管理</el-button>
    </header>

    <el-card v-if="pageState === 'loading'" shadow="never" class="page-card">
      <el-skeleton :rows="5" animated />
    </el-card>

    <el-alert v-else-if="pageState === 'unauthenticated'" type="info" :closable="false" show-icon
      title="尚未登录">
      <el-button type="primary" size="small" class="mt8"
        @click="router.push({ name: 'login', query: { redirect: route.fullPath } })">去登录</el-button>
    </el-alert>

    <el-alert v-else-if="pageState === 'notfound'" type="info" :closable="false" show-icon
      title="职位不存在，或不属于当前账号。" />

    <el-alert v-else-if="pageState === 'error'" type="error" :closable="false" show-icon
      title="加载失败" :description="pageError ?? undefined" />

    <template v-else-if="job">
      <el-card shadow="never" class="page-card">
        <template #header>
          <div class="card-head">
            <span>{{ job.title }}</span>
            <div class="head-actions">
              <el-tag size="small" :type="jobStatusTagType(job.lifecycleStatus)">
                {{ jobStatusLabel(job.lifecycleStatus) }}
              </el-tag>
              <el-button size="small" type="primary" :loading="linking" @click="startMaterialFlow">
                为此职位生成求职材料
              </el-button>
            </div>
          </div>
        </template>

        <el-alert v-if="linkNotice" :type="linkNotice.type" :closable="false" show-icon
          :title="linkNotice.text" class="mb8" />

        <el-descriptions :column="isNarrow ? 1 : 2" border size="small">
          <el-descriptions-item label="公司">{{ job.company }}</el-descriptions-item>
          <el-descriptions-item label="工作地点">{{ job.location ?? '—' }}</el-descriptions-item>
          <el-descriptions-item label="薪资">{{ job.salaryText ?? '—' }}</el-descriptions-item>
          <el-descriptions-item label="来源平台">{{ sourceText(job.sourcePlatform) }}</el-descriptions-item>
          <el-descriptions-item label="原始链接">
            <a v-if="job.sourceUrl" :href="job.sourceUrl" target="_blank" rel="noopener noreferrer">
              {{ job.sourceUrl }}
            </a>
            <span v-else>—（未填写）</span>
          </el-descriptions-item>
          <el-descriptions-item label="首次 / 最近更新">
            {{ formatTime(job.firstSeen) }} / {{ formatTime(job.updatedAt) }}
          </el-descriptions-item>
        </el-descriptions>

        <h4 class="section-title">职位描述（原始 JD）</h4>
        <pre class="jd-block">{{ job.jdText ?? '（未填写职位描述）' }}</pre>

        <h4 class="section-title">字段来源（人工录入）</h4>
        <el-empty v-if="job.provenance.length === 0" description="没有字段来源记录" :image-size="60" />
        <el-table v-else :data="job.provenance" size="small" border>
          <el-table-column prop="field" label="字段" width="140">
            <template #default="{ row }">{{ fieldLabel(row.field) }}</template>
          </el-table-column>
          <el-table-column prop="sourceType" label="来源类型" width="120">
            <template #default="{ row }">{{ sourceTypeLabel(row.sourceType) }}</template>
          </el-table-column>
          <el-table-column prop="sourceRef" label="来源引用" min-width="160">
            <template #default="{ row }">{{ sourceText(row.sourceRef) }}</template>
          </el-table-column>
          <el-table-column prop="versionNo" label="版本" width="80" />
          <el-table-column prop="changedAt" label="变更时间" width="190">
            <template #default="{ row }">{{ formatTime(row.changedAt) }}</template>
          </el-table-column>
        </el-table>
      </el-card>

      <!-- E11-4：AI 匹配结果 -->
      <el-card shadow="never" class="page-card">
        <template #header>
          <div class="card-head">
            <span>最近匹配结果</span>
            <div class="head-actions">
              <el-button size="small" @click="jobId !== null && loadMatch(jobId)">刷新</el-button>
              <el-button size="small" @click="router.push('/matches')">去发起匹配</el-button>
            </div>
          </div>
        </template>

        <el-alert v-if="matchError" type="error" :closable="false" show-icon
          title="匹配结果加载失败" :description="matchError" />

        <div v-else-if="matchLoading" v-loading="true" class="match-loading" />

        <el-empty v-else-if="matchEmpty" description="该职位还没有匹配记录">
          <el-button type="primary" size="small" @click="router.push('/matches')">去匹配页发起</el-button>
        </el-empty>

        <template v-else-if="matchDetail">
          <div class="match-summary">
            <div class="match-score">
              <span class="match-score-number">
                {{ matchDetail.report.scoreTotal === null ? '—' : matchDetail.report.scoreTotal }}
              </span>
              <span class="match-score-label">总分（0–100，服务端计算）</span>
            </div>
            <div class="match-facts">
              <div>
                <el-tag :type="verdictTagType(matchDetail.report.overallVerdict)" size="small">
                  {{ verdictLabel(matchDetail.report.overallVerdict) }}
                </el-tag>
                <span class="fact-note">整体判定</span>
              </div>
              <div class="fact-line">
                覆盖率 {{ Math.round(matchDetail.report.coverage * 100) }}% ·
                要求 {{ matchDetail.report.summary.totalRequirements }} 项（已评估
                {{ matchDetail.report.summary.evaluatedRequirements }}）
              </div>
              <div class="fact-line">
                匹配 {{ matchDetail.report.summary.matchedCount }} ·
                部分 {{ matchDetail.report.summary.partiallyMatchedCount }} ·
                不匹配 {{ matchDetail.report.summary.notMatchedCount }} ·
                证据不足 {{ matchDetail.report.summary.insufficientEvidenceCount }} ·
                证据冲突 {{ matchDetail.report.summary.conflictingEvidenceCount }}
              </div>
              <div class="fact-line">
                模型 {{ matchDetail.report.modelVersion }} ·
                权重 {{ matchDetail.report.weightConfigVersion }} ·
                证据来源 {{ matchDetail.report.evidenceSource }}
              </div>
            </div>
          </div>

          <el-alert class="mt8" type="info" :closable="false" show-icon
            title="“证据不足”不等于“不具备”"
            description="「证据不足」表示简历里没有可用证据；「不匹配」才表示存在明确的相反证据。两者分开展示，不合并。" />

          <div v-for="group in groupedRequirements" :key="group.key" class="verdict-group">
            <div class="verdict-head">
              <el-tag size="small" :type="verdictTagType(group.key)">{{ group.label }}</el-tag>
              <span class="verdict-count">{{ group.items.length }} 项</span>
              <span class="verdict-hint">{{ group.hint }}</span>
            </div>
            <el-table :data="group.items" size="small" border>
              <el-table-column label="要求" min-width="220">
                <template #default="{ row }">{{ row.rawText }}</template>
              </el-table-column>
              <el-table-column label="类别 / 级别" width="150">
                <template #default="{ row }">{{ categoryLabel(row.category) }} / {{ levelLabel(row.level) }}</template>
              </el-table-column>
              <el-table-column label="说明" min-width="200">
                <template #default="{ row }">{{ row.explanation }}</template>
              </el-table-column>
              <el-table-column label="证据（可追溯到事实与证据）" min-width="260">
                <template #default="{ row }">{{ requirementEvidence(row) }}</template>
              </el-table-column>
            </el-table>
          </div>

          <p class="hint mt8">
            本面板只读：分数、判定与证据均来自服务端报告，前端不重算、不补证据。
            完整报告（含维度得分与建议）请到
            <el-button link type="primary" size="small" @click="router.push('/matches')">匹配页</el-button>
            查看。
          </p>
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

.page-card {
  width: 100%;
}

.card-head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 8px;
  flex-wrap: wrap;
}

.head-actions {
  display: flex;
  gap: 8px;
  align-items: center;
  flex-wrap: wrap;
}

.section-title {
  margin: 16px 0 8px;
  font-size: 13px;
  font-weight: 600;
}

.jd-block {
  margin: 0;
  padding: 12px;
  max-height: 40vh;
  overflow: auto;
  white-space: pre-wrap;
  word-break: break-word;
  font-family: ui-monospace, SFMono-Regular, Menlo, Consolas, monospace;
  font-size: 12px;
  line-height: 1.7;
  background: var(--el-fill-color-light);
  border-radius: 4px;
}

.match-loading {
  height: 80px;
}

.match-summary {
  display: flex;
  gap: 20px;
  flex-wrap: wrap;
  align-items: flex-start;
}

.match-score {
  display: flex;
  flex-direction: column;
  align-items: center;
  min-width: 110px;
}

.match-score-number {
  font-size: 32px;
  font-weight: 600;
  line-height: 1.1;
}

.match-score-label {
  font-size: 11px;
  color: var(--el-text-color-secondary);
  text-align: center;
}

.match-facts {
  display: flex;
  flex-direction: column;
  gap: 6px;
  font-size: 13px;
}

.fact-note {
  margin-left: 6px;
  font-size: 12px;
  color: var(--el-text-color-secondary);
}

.fact-line {
  color: var(--el-text-color-regular);
  font-size: 12px;
}

.verdict-group {
  margin-top: 14px;
}

.verdict-head {
  display: flex;
  align-items: center;
  gap: 8px;
  margin-bottom: 6px;
}

.verdict-count {
  font-size: 12px;
  font-weight: 600;
}

.verdict-hint {
  font-size: 11px;
  color: var(--el-text-color-secondary);
}

.hint {
  margin: 0;
  font-size: 12px;
  color: var(--el-text-color-secondary);
}

.mt8 {
  margin-top: 8px;
}

.mb8 {
  margin-bottom: 8px;
}
</style>
