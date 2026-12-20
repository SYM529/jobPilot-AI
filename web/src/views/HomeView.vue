<script setup lang="ts">
import { computed, onMounted, ref } from 'vue'
import { useRouter } from 'vue-router'

import { ApiError } from '../api/errors'
import { fetchHealth, fetchReadiness, type ReadinessPayload } from '../api/health'
import type { HealthPayload } from '../api/types'
import { useAppStore } from '../stores/app'
import { listResumes } from '../api/resumes'
import { listClaims } from '../api/claims'
import { listJobs, type JobSummary } from '../api/jobs'
import { listMatches, type MatchSummary } from '../api/matches'
import { getDashboardSummary, highMatchRuleLabels, type DashboardSummary } from '../api/dashboard'
import { useAuthStore } from '../stores/auth'
import AppIcon from '../components/AppIcon.vue'
import { formatDateTime } from '../utils/datetime'

/**
 * 工作台（E.5-A）：核心业务闭环的入口。
 *
 * 四个数字全部来自真实 API（分页 total），不加载全量数据、不展示假数据；
 * 后端不可用时各卡片独立显示"暂不可用"，不互相拖垮。
 */
const appStore = useAppStore()
const router = useRouter()
const authStore = useAuthStore()

/** 后端健康/就绪状态中文（UP → 正常，READY → 就绪，DOWN → 异常）。 */
function healthStatusText(value: string): string {
  if (value === 'UP') return '正常'
  if (value === 'READY') return '就绪'
  if (value === 'DOWN') return '异常'
  return value
}

/** 就绪检查项名称中文（database → 数据库，ai → AI 服务）。 */
function checkNameText(name: string): string {
  if (name === 'database') return '数据库'
  if (name === 'ai') return 'AI 服务'
  return name
}

/** 就绪检查项状态中文（UP → 正常，其它 → 异常）。 */
function checkStatusText(status: string): string {
  return status === 'UP' ? '正常' : '异常'
}

/** 匹配判定中文（与匹配页口径一致）。 */
const VERDICT_TEXT: Record<string, string> = {
  matched: '已满足',
  partially_matched: '部分满足',
  not_matched: '不满足',
  insufficient_evidence: '证据不足',
  conflicting_evidence: '证据冲突'
}

const loading = ref(false)
/**
 * 首次进入时先尝试用 refresh cookie 恢复会话（E.2-C2-c）。
 *
 * <p>工作台是落地页、没有 `requiresAuth`，路由守卫不会替它恢复会话；
 * 若这里不主动恢复，刷新页面后内存 access token 丢失，就会把已登录用户
 * 误判为未登录并显示"请先登录"，表现为工作台异常。
 */
const sessionChecking = ref(false)
const health = ref<HealthPayload | null>(null)
const errorText = ref<string | null>(null)
/** 就绪状态（数据库 + AI 真实探活）；null 表示加载中或检查失败。 */
const readiness = ref<ReadinessPayload | null>(null)
const readinessError = ref<string | null>(null)

/**
 * 各数据块的失败原因（不静默吞掉）。
 *
 * <p>原先各请求失败只把数字置为 null（页面显示 `—`），用户与排障者都看不到
 * 究竟是哪一个接口失败、失败原因与 requestId。这里把真实原因收集起来统一展示，
 * 其他卡片仍独立加载、互不拖垮。
 */
const loadNotes = ref<Array<{ section: string; message: string }>>([])

const counts = ref({
  resumes: null as number | null,
  claims: null as number | null,
  pendingClaims: null as number | null,
  jobs: null as number | null,
  matches: null as number | null
})

/** E.11 / E11-1：职位工作台概览（独立加载，单个失败不拖垮整页）。 */
const dashboard = ref<DashboardSummary | null>(null)
const dashboardError = ref<string | null>(null)
const recentJobs = ref<JobSummary[]>([])
const recentJobsError = ref<string | null>(null)
const recentMatches = ref<MatchSummary[]>([])
const recentMatchesError = ref<string | null>(null)

/** 高匹配口径说明（来自后端口径标识，前端不硬编码业务规则）。 */
const highMatchRuleText = computed(() =>
  dashboard.value === null
    ? ''
    : (highMatchRuleLabels[dashboard.value.highMatchRule] ?? dashboard.value.highMatchRule)
)

/** 有匹配结果的职位占职位总数的比例说明（仅做展示文案，不重算业务指标）。 */
const matchedCoverageText = computed(() => {
  if (dashboard.value === null || dashboard.value.jobTotal === 0) return ''
  return `${dashboard.value.jobMatched} / ${dashboard.value.jobTotal}`
})

/** 把分子/分母转成 0–100 整数百分比；数据缺失或分母为 0 时返回 null（显示 —，不伪造）。 */
function pct(num: number | null | undefined, den: number | null | undefined): number | null {
  if (num == null || den == null || den === 0) return null
  return Math.min(100, Math.max(0, Math.round((num / den) * 100)))
}
const matchCoveragePct = computed(() => pct(dashboard.value?.jobMatched, dashboard.value?.jobTotal))
const highMatchPct = computed(() => pct(dashboard.value?.jobHighMatch, dashboard.value?.jobTotal))
const claimConfirmPct = computed(() => {
  const total = counts.value.claims
  const pending = counts.value.pendingClaims
  return total == null || pending == null ? null : pct(total - pending, total)
})

const isLoggedIn = computed(() => authStore.authenticated)

const displayName = computed(() => authStore.user?.displayName ?? '')

/** 工作台下一步引导：根据真实统计提示，数据未就绪时返回空串不误导。 */
const nextStep = computed(() => {
  if (!isLoggedIn.value) return '登录后开始使用工作台'
  const { resumes, jobs, matches, claims, pendingClaims } = counts.value
  if (resumes === null || jobs === null || matches === null || claims === null || pendingClaims === null) return ''
  if (resumes === 0) return '先上传一份简历，建立求职档案'
  if (pendingClaims > 0) return `确认 ${pendingClaims} 条待办事实，即可参与匹配`
  if (jobs === 0) return '添加第一个职位，粘贴完整 JD'
  if (matches === 0) return '发起第一次匹配，得到有证据的报告'
  return '工作流已就绪，可继续添加职位或发起匹配'
})

const workflowCards = computed(() => [
  {
    path: '/resumes',
    label: '我的简历',
    icon: 'resume',
    count: counts.value.resumes,
    desc: '上传 PDF/DOCX，查看解析文本与版本历史'
  },
  {
    path: '/claims',
    label: '我的事实库',
    icon: 'claims',
    count: counts.value.claims,
    badge:
      counts.value.pendingClaims !== null && counts.value.pendingClaims > 0
        ? `${counts.value.pendingClaims} 条待确认`
        : null,
    desc: '确认过的事实才会进入匹配；AI 抽取的内容需要你人工确认'
  },
  {
    path: '/jobs',
    label: '我的职位',
    icon: 'jobs',
    count: counts.value.jobs,
    desc: '粘贴完整职位描述，保存职位信息与来源'
  },
  {
    path: '/matches',
    label: '我的匹配结果',
    icon: 'matches',
    count: counts.value.matches,
    desc: '选择简历版本与职位，得到有证据、有解释的匹配报告'
  },
  {
    path: '/applications',
    label: '申请与材料',
    icon: 'applications',
    count: null,
    desc: '查看材料版本、审批状态与投递进展（用户自述）；本系统不自动投递'
  }
])

/** 主流程 4 步（注入序号）与辅助入口（降权展示）。 */
const mainFlowCards = computed(() =>
  workflowCards.value.slice(0, 4).map((card, index) => ({ ...card, step: index + 1 })))
const assistCards = computed(() => workflowCards.value.slice(4))

/** 把未知异常转为可读文案（ApiError 含业务码与 requestId，便于报障）。 */
function describeError(error: unknown): string {
  return error instanceof ApiError ? error.toDisplayText() : '加载失败'
}

async function loadWorkspace(): Promise<void> {
  loading.value = true
  errorText.value = null
  loadNotes.value = []
  dashboardError.value = null
  recentJobsError.value = null
  recentMatchesError.value = null
  // 各请求独立失败：一张卡片不可用不影响其它卡片
  const tasks: Array<Promise<void>> = [
    listResumes()
      .then((items) => {
        if (!Array.isArray(items)) {
          throw new Error('简历列表响应结构不符合约定')
        }
        counts.value.resumes = items.length
      })
      .catch((error) => {
        counts.value.resumes = null
        loadNotes.value.push({ section: '简历统计', message: describeError(error) })
      }),
    listClaims({ page: 1, pageSize: 1 })
      .then((result) => {
        counts.value.claims = result.total
      })
      .catch((error) => {
        counts.value.claims = null
        loadNotes.value.push({ section: '事实总数', message: describeError(error) })
      }),
    listClaims({ page: 1, pageSize: 1, status: 'needs_review' })
      .then((result) => {
        counts.value.pendingClaims = result.total
      })
      .catch((error) => {
        counts.value.pendingClaims = null
        loadNotes.value.push({ section: '待确认事实', message: describeError(error) })
      }),
    listJobs({ page: 1, pageSize: 1 })
      .then((result) => {
        counts.value.jobs = result.total
      })
      .catch((error) => {
        counts.value.jobs = null
        loadNotes.value.push({ section: '职位统计', message: describeError(error) })
      }),
    listMatches({ page: 1, pageSize: 1 })
      .then((result) => {
        counts.value.matches = result.total
      })
      .catch((error) => {
        counts.value.matches = null
        loadNotes.value.push({ section: '匹配统计', message: describeError(error) })
      }),
    fetchHealth()
      .then((envelope) => {
        health.value = envelope.data
        appStore.recordRequestId(envelope.requestId)
      })
      .catch(() => {
        health.value = null
      }),
    fetchReadiness()
      .then((envelope) => {
        readiness.value = envelope.data
        readinessError.value = null
        appStore.recordRequestId(envelope.requestId)
      })
      .catch((error) => {
        readiness.value = null
        readinessError.value = describeError(error)
      }),
    // E.11：工作台计数（独立失败，不影响其它卡片）
    getDashboardSummary()
      .then((summary) => {
        dashboard.value = summary
        dashboardError.value = null
      })
      .catch((error) => {
        dashboard.value = null
        dashboardError.value = '工作台统计暂不可用：' + describeError(error)
      }),
    // 最近更新的职位（复用既有分页接口，只取 5 条）
    listJobs({ page: 1, pageSize: 5, sort: 'updatedAt,desc' })
      .then((result) => {
        recentJobs.value = result.items
        recentJobsError.value = null
      })
      .catch((error) => {
        recentJobs.value = []
        recentJobsError.value = '最近职位暂不可用：' + describeError(error)
      }),
    // 最近的匹配结果
    listMatches({ page: 1, pageSize: 5 })
      .then((result) => {
        recentMatches.value = result.items
        recentMatchesError.value = null
      })
      .catch((error) => {
        recentMatches.value = []
        recentMatchesError.value = '最近匹配暂不可用：' + describeError(error)
      })
  ]
  try {
    await Promise.all(tasks)
    if (health.value === null) {
      errorText.value = '后端暂时不可达：业务数据无法加载。这不是"你没有数据"。'
      appStore.clearError()
    }
  } finally {
    loading.value = false
  }
}

onMounted(async () => {
  if (!isLoggedIn.value) {
    sessionChecking.value = true
    try {
      const restored = await authStore.restoreSession()
      if (!restored) {
        return
      }
    } catch {
      // 恢复失败按未登录处理，由页面展示登录入口；不伪造已登录状态
      return
    } finally {
      sessionChecking.value = false
    }
  }
  await loadWorkspace()
})
</script>

<template>
  <section class="page">
    <header class="hero hero-bar">
      <div class="hero-copy">
        <h1 class="hero-title">欢迎回来<span v-if="displayName">，{{ displayName }}</span></h1>
        <p class="hero-next" v-if="nextStep">{{ nextStep }}</p>
      </div>
      <div class="hero-actions">
        <el-button type="primary" @click="router.push('/resumes')">
          <AppIcon name="upload" :size="16" class="btn-icon" />
          上传简历
        </el-button>
        <el-button @click="router.push('/jobs')">
          <AppIcon name="plus" :size="16" class="btn-icon" />
          添加职位
        </el-button>
        <el-button text type="primary" @click="router.push('/matches')">
          发起匹配
          <AppIcon name="arrow" :size="14" class="btn-icon-right" />
        </el-button>
      </div>
    </header>

    <el-card v-if="sessionChecking" shadow="never" class="page-card">
      <el-skeleton :rows="4" animated />
    </el-card>

    <el-alert
      v-else-if="!isLoggedIn"
      type="info"
      :closable="false"
      show-icon
      title="请先登录后再使用工作台。"
    >
      <el-button size="small" type="primary" class="login-btn" @click="router.push('/login')">
        前往登录
      </el-button>
    </el-alert>

    <template v-else>
      <el-alert v-if="loadNotes.length > 0" type="warning" :closable="false" show-icon
        title="部分数据加载失败（其他卡片不受影响）">
        <ul class="load-notes">
          <li v-for="(note, index) in loadNotes" :key="index">
            {{ note.section }}：{{ note.message }}
          </li>
        </ul>
      </el-alert>

      <div class="flow-grid" v-loading="loading">
        <el-card
          v-for="card in mainFlowCards"
          :key="card.path"
          shadow="hover"
          class="flow-card flow-step-card"
          @click="router.push(card.path)"
        >
          <div class="flow-card-body">
            <span class="flow-step">{{ card.step }}</span>
            <div class="flow-meta">
              <div class="flow-top">
                <span class="flow-label">{{ card.label }}</span>
                <el-tag v-if="card.badge" size="small" type="warning">{{ card.badge }}</el-tag>
              </div>
              <p class="flow-desc">{{ card.desc }}</p>
            </div>
            <div class="flow-count">
              <span v-if="card.count === null" class="flow-na">—</span>
              <span v-else class="flow-number">{{ card.count }}</span>
            </div>
            <span class="flow-arrow"><AppIcon name="arrow" :size="16" /></span>
          </div>
        </el-card>
      </div>

      <div class="assist-row">
        <el-button v-for="card in assistCards" :key="card.path" text type="primary"
          @click="router.push(card.path)">{{ card.label }} →</el-button>
      </div>

      <!-- E.11 / E11-1：职位工作台概览 -->
      <el-card shadow="never" class="page-card">
        <template #header>
          <div class="card-head">
            <span>职位概览</span>
            <el-button size="small" @click="router.push('/jobs')">进入职位中心</el-button>
          </div>
        </template>

        <el-alert v-if="dashboardError" type="warning" :closable="false" show-icon
          :title="dashboardError" description="点击右上角刷新重试。" />

        <div v-else class="stat-grid">
          <div class="stat stat-clickable" role="button" tabindex="0" title="打开职位管理"
            @click="router.push('/jobs')" @keydown.enter="router.push('/jobs')">
            <div class="stat-number">{{ dashboard?.jobTotal ?? '—' }}</div>
            <div class="stat-label">职位总数</div>
            <div class="stat-note">不含已删除</div>
          </div>
          <div class="stat stat-clickable" role="button" tabindex="0" title="打开职位管理"
            @click="router.push('/jobs')" @keydown.enter="router.push('/jobs')">
            <div class="stat-number">{{ dashboard?.jobActive ?? '—' }}</div>
            <div class="stat-label">进行中</div>
            <div class="stat-note">状态为进行中的职位</div>
          </div>
          <div class="stat stat-clickable" role="button" tabindex="0" title="打开职位匹配"
            @click="router.push('/matches')" @keydown.enter="router.push('/matches')">
            <div class="stat-number">{{ dashboard?.jobMatched ?? '—' }}</div>
            <div class="stat-label">已有匹配结果</div>
            <div class="stat-bar" v-if="matchCoveragePct !== null">
              <span :style="{ width: matchCoveragePct + '%' }"></span>
            </div>
            <div class="stat-note">
              {{ matchedCoverageText ? `覆盖 ${matchedCoverageText} 个职位` : '去重后的职位数' }}
            </div>
          </div>
          <div class="stat stat-clickable" role="button" tabindex="0" title="打开职位匹配"
            @click="router.push('/matches')" @keydown.enter="router.push('/matches')">
            <div class="stat-number">{{ dashboard?.jobHighMatch ?? '—' }}</div>
            <div class="stat-label">高匹配职位</div>
            <div class="stat-bar" v-if="highMatchPct !== null">
              <span :style="{ width: highMatchPct + '%' }"></span>
            </div>
            <div class="stat-note">{{ highMatchRuleText || '高匹配标准' }}</div>
          </div>
          <div class="stat stat-clickable" role="button" tabindex="0" title="打开事实库"
            @click="router.push('/claims')" @keydown.enter="router.push('/claims')">
            <div class="stat-number">{{ claimConfirmPct === null ? '—' : claimConfirmPct + '%' }}</div>
            <div class="stat-label">事实确认进度</div>
            <div class="stat-bar" v-if="claimConfirmPct !== null">
              <span :style="{ width: claimConfirmPct + '%' }"></span>
            </div>
            <div class="stat-note">已确认事实占比</div>
          </div>
        </div>

        <div class="recent-grid mt12">
          <div>
            <div class="recent-head">
              <span>最近更新的职位</span>
              <el-button link type="primary" size="small" @click="router.push('/jobs')">全部</el-button>
            </div>
            <el-alert v-if="recentJobsError" type="warning" :closable="false" show-icon
              :title="recentJobsError" />
            <el-empty v-else-if="recentJobs.length === 0" description="还没有职位，去职位中心粘贴一份 JD"
              :image-size="60" />
            <ul v-else class="recent-list">
              <li v-for="job in recentJobs" :key="job.id" @click="router.push(`/jobs/${job.id}`)">
                <span class="recent-title">{{ job.title }}</span>
                <span class="recent-meta">{{ job.company }} · {{ job.location ?? '地点未填' }}</span>
                <span class="recent-time">{{ formatDateTime(job.updatedAt) }}</span>
              </li>
            </ul>
          </div>
          <div>
            <div class="recent-head">
              <span>最近的匹配结果</span>
              <el-button link type="primary" size="small" @click="router.push('/matches')">全部</el-button>
            </div>
            <el-alert v-if="recentMatchesError" type="warning" :closable="false" show-icon
              :title="recentMatchesError" />
            <el-empty v-else-if="recentMatches.length === 0" description="还没有匹配结果，去匹配页发起一次"
              :image-size="60" />
            <ul v-else class="recent-list">
              <li v-for="match in recentMatches" :key="match.id"
                :title="'打开职位 #' + match.jobId + ' 的详情（查看对应匹配报告请到匹配页）'"
                @click="router.push(`/jobs/${match.jobId}`)">
                <span class="recent-title">职位 #{{ match.jobId }} · 匹配报告</span>
                <span class="recent-meta">
                  分数 {{ match.scoreTotal ?? '—' }} ·
                  {{ VERDICT_TEXT[match.verdict] ?? match.verdict }}
                </span>
                <span class="recent-time">{{ formatDateTime(match.createdAt) }}</span>
              </li>
            </ul>
          </div>
        </div>
      </el-card>

      <el-card shadow="never" class="page-card">
        <template #header>
          <div class="card-head">
            <span>核心工作流</span>
            <el-button size="small" :loading="loading" @click="loadWorkspace">刷新</el-button>
          </div>
        </template>
        <ol class="flow-steps">
          <li>
            <b>上传简历</b>：PDF/DOCX → 服务端解析 → 得到可编辑的文本版本（/resumes）。
          </li>
          <li>
            <b>建立并确认事实</b>：在事实库手动添加自己的事实并确认
            （/claims）；只有<b>你确认过</b>的事实才会进入匹配。
          </li>
          <li><b>添加职位</b>：粘贴完整职位描述（/jobs），来源信息自动留痕。</li>
          <li>
            <b>发起匹配</b>：选择简历版本与职位（/matches），
            得到分数 + 覆盖率 + 逐条证据的报告。
          </li>
          <li><b>审查报告</b>：核对每条结论的简历原文锚点与陈述证据。</li>
          <li>
            <b>准备与审批材料</b>：从匹配结果进入申请材料（/applications），
            选择职位与材料类型生成草稿，核对事实引用后由你本人发起人工审批。
            <b>材料批准不等于已投递</b>。
          </li>
          <li>
            <b>自行完成外部投递</b>：本系统不登录招聘平台、不自动投递、不发送招聘消息；
            请你在平台自行完成投递，再回到申请与材料工作区手动记录（用户自述，未经平台验证）。
          </li>
          <li>
            <b>跟踪申请进展</b>：在 /applications 查看申请状态、审批记录与活动时间线，
            记录投递结果与后续进展；来源始终区分用户自述与平台验证。
          </li>
        </ol>
        <p class="hint">
          事实由简历自动抽取，<b>只有你逐条确认后才会参与匹配</b>；每条事实都能追溯到简历原文。
        </p>
      </el-card>

      <el-card shadow="never" class="page-card">
        <template #header>
          <div class="card-head">
            <span>后端连通性</span>
          </div>
        </template>
        <el-descriptions v-if="health" :column="1" border size="small" class="health-desc">
          <el-descriptions-item label="状态">{{ healthStatusText(health.status) }}</el-descriptions-item>
          <el-descriptions-item label="服务名">{{ health.service }}</el-descriptions-item>
          <el-descriptions-item label="服务端时间">{{ formatDateTime(health.time) }}</el-descriptions-item>
        </el-descriptions>
        <el-descriptions v-if="readiness" :column="1" border size="small" class="mt8 health-desc">
          <el-descriptions-item label="就绪状态">{{ healthStatusText(readiness.status) }}</el-descriptions-item>
          <el-descriptions-item label="检查时间">{{ formatDateTime(readiness.checkedAt) }}</el-descriptions-item>
          <el-descriptions-item v-for="check in readiness.checks" :key="check.name"
            :label="checkNameText(check.name)">
            <el-tag :type="check.status === 'UP' ? 'success' : 'danger'" size="small">
              {{ checkStatusText(check.status) }}
            </el-tag>
            <span v-if="check.detail"> — {{ check.detail }}</span>
          </el-descriptions-item>
        </el-descriptions>
        <el-alert v-if="readinessError" class="mt8" type="warning" :closable="false" show-icon
          title="就绪检查未通过"
          :description="readinessError" />
        <el-alert
          v-else-if="errorText"
          type="error"
          :closable="false"
          show-icon
          title="无法获取后端状态"
          :description="errorText"
        />
        <p v-else-if="!health && !readiness" class="hint">加载中…</p>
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
  font-size: 22px;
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
  align-items: center;
  justify-content: space-between;
  gap: 12px;
}

.hint {
  margin: 0;
  font-size: 13px;
  color: var(--el-text-color-secondary);
}

.flow-grid {
  display: grid;
  grid-template-columns: repeat(auto-fit, minmax(240px, 1fr));
  gap: 12px;
}

.flow-card {
  cursor: pointer;
}

.flow-card-body {
  display: flex;
  align-items: center;
  gap: 14px;
}

.flow-count {
  min-width: 56px;
  text-align: center;
}

.flow-number {
  font-size: 28px;
  font-weight: 600;
}

.flow-na {
  color: var(--el-text-color-secondary);
  font-size: 18px;
}

.flow-meta {
  display: flex;
  flex-direction: column;
  gap: 4px;
}

.flow-label {
  font-weight: 600;
}

.flow-desc {
  margin: 0;
  font-size: 12px;
  color: var(--el-text-color-secondary);
  line-height: 1.5;
}

.flow-steps {
  margin: 0;
  padding-left: 18px;
  line-height: 2;
  font-size: 13px;
}

.login-btn {
  margin-top: 8px;
}

.load-notes {
  margin: 0;
  padding-left: 18px;
  font-size: 12px;
  line-height: 1.7;
  word-break: break-word;
}

/* E.11 / E11-1：职位概览 */
.stat-grid {
  display: grid;
  grid-template-columns: repeat(auto-fit, minmax(140px, 1fr));
  gap: 12px;
}

.stat {
  padding: 10px 12px;
  border: 1px solid var(--el-border-color-lighter);
  border-radius: 6px;
}

.stat-clickable {
  cursor: pointer;
}

.stat-clickable:hover,
.stat-clickable:focus-visible {
  border-color: var(--el-color-primary);
  background: var(--el-fill-color-light);
  outline: none;
}

.stat-number {
  font-size: 24px;
  font-weight: 600;
  line-height: 1.2;
}

.stat-label {
  font-size: 13px;
  margin-top: 2px;
}

.stat-note {
  font-size: 11px;
  color: var(--el-text-color-secondary);
  margin-top: 2px;
  line-height: 1.4;
}

.mt8 {
  margin-top: 8px;
}

/**
 * 健康检查的两张 descriptions 上下叠放：标签列宽度按各自内容自适应，
 * 于是第二张的「就绪状态 / database / ai」会把标签列压窄，两组值列对不齐。
 * 这里给两者同一个固定标签宽度（border 模式下标签是 th，需同时给 width 与 min-width，
 * 否则 table-layout:auto 仍可能按内容回收）。
 */
.health-desc :deep(.el-descriptions__label) {
  width: 180px;
  min-width: 180px;
}

.mt12 {
  margin-top: 12px;
}

.recent-grid {
  display: grid;
  grid-template-columns: repeat(auto-fit, minmax(280px, 1fr));
  gap: 16px;
}

.recent-head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  font-size: 13px;
  font-weight: 600;
  margin-bottom: 6px;
}

.recent-list {
  margin: 0;
  padding: 0;
  list-style: none;
}

.recent-list li {
  display: grid;
  grid-template-columns: 1fr auto;
  gap: 2px 8px;
  padding: 6px 8px;
  border-radius: 4px;
  cursor: pointer;
}

.recent-list li:hover {
  background: var(--el-fill-color-light);
}

.recent-title {
  font-size: 13px;
  font-weight: 500;
}

.recent-meta {
  grid-column: 1;
  font-size: 12px;
  color: var(--el-text-color-secondary);
}

.recent-time {
  grid-row: 1 / span 2;
  grid-column: 2;
  align-self: center;
  font-size: 11px;
  color: var(--el-text-color-secondary);
  white-space: nowrap;
}

/* ============================================================
 * 现代 SaaS 视觉：欢迎区 / 指标卡 / 工作流卡
 * ============================================================ */

.hero {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  justify-content: space-between;
  gap: 12px 20px;
  padding: 20px 26px;
  border-radius: 16px;
  border: 1px solid var(--jp-border);
  background: var(--jp-surface);
  box-shadow: var(--jp-shadow-card);
}

.hero-copy {
  flex: 1 1 240px;
  min-width: 0;
}

.hero-title {
  margin: 0;
  font-size: 22px;
  font-weight: 700;
  letter-spacing: -0.02em;
  color: var(--jp-text);
}

.hero-next {
  margin: 6px 0 0;
  font-size: 13.5px;
  color: var(--jp-primary);
}

.hero-actions {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: 10px;
  flex-shrink: 0;
  margin-top: 0;
}

.hero-actions .el-button + .el-button {
  margin-left: 0;
}

.flow-step {
  flex: 0 0 30px;
  width: 30px;
  height: 30px;
  display: inline-flex;
  align-items: center;
  justify-content: center;
  border-radius: 50%;
  background: var(--jp-primary-soft);
  color: var(--jp-primary);
  font-size: 14px;
  font-weight: 700;
}

.assist-row {
  display: flex;
  flex-wrap: wrap;
  gap: 4px 8px;
  margin-top: -4px;
}

.flow-icon {
  display: inline-flex;
  align-items: center;
  justify-content: center;
  flex: 0 0 44px;
  width: 44px;
  height: 44px;
  border-radius: 12px;
  color: var(--jp-primary);
  background: var(--jp-primary-soft);
}

.flow-meta {
  flex: 1;
  min-width: 0;
}

/**
 * 标题与徽标同一行时，卡片变窄（三列布局）会出现徽标把标题压成竖排的情况。
 * 允许换行：徽标整体落到第二行，标题始终保持横排。
 */
.flow-top {
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: 6px 8px;
}

.flow-label {
  white-space: nowrap;
}

.flow-count {
  min-width: 52px;
  text-align: right;
}

.flow-arrow {
  display: inline-flex;
  color: #c9c4b8;
  transition: transform 0.18s ease, color 0.18s ease;
}

.flow-card:hover .flow-arrow {
  transform: translateX(3px);
  color: var(--jp-primary);
}

.stat {
  position: relative;
  overflow: hidden;
  padding: 16px 16px 14px;
  border: 1px solid var(--jp-border);
  border-radius: 14px;
  background: #fffdf9;
  transition: transform 0.18s ease, box-shadow 0.18s ease,
    border-color 0.18s ease;
}

.stat::before {
  content: "";
  position: absolute;
  left: 0;
  top: 12px;
  bottom: 12px;
  width: 3px;
  border-radius: 0 3px 3px 0;
  background: linear-gradient(180deg, #14b8a6, #99f6e4);
}

.stat-clickable:hover,
.stat-clickable:focus-visible {
  transform: translateY(-2px);
  border-color: var(--el-color-primary-light-7);
  box-shadow: var(--jp-shadow-card);
  background: #fffdf9;
  outline: none;
}

.stat-number {
  font-size: 27px;
  font-weight: 700;
  letter-spacing: -0.02em;
  color: #1e2a27;
}

.stat-label {
  margin-top: 4px;
  font-size: 13px;
  font-weight: 600;
  color: var(--jp-text);
}

.stat-note {
  margin-top: 4px;
  font-size: 11.5px;
  line-height: 1.5;
  color: var(--jp-text-muted);
}

.stat-bar {
  margin-top: 8px;
  height: 5px;
  border-radius: 999px;
  background: var(--jp-primary-soft);
  overflow: hidden;
}

.stat-bar span {
  display: block;
  height: 100%;
  border-radius: 999px;
  background: var(--jp-primary);
  transition: width 0.3s ease;
}

.flow-steps {
  counter-reset: step;
  margin: 0;
  padding: 0;
  list-style: none;
  display: flex;
  flex-direction: column;
  gap: 12px;
  font-size: 13px;
  line-height: 1.75;
}

.flow-steps li {
  position: relative;
  padding-left: 38px;
}

.flow-steps li::before {
  counter-increment: step;
  content: counter(step);
  position: absolute;
  left: 0;
  top: 0;
  display: flex;
  align-items: center;
  justify-content: center;
  width: 24px;
  height: 24px;
  border-radius: 50%;
  background: var(--jp-primary-soft);
  color: var(--jp-primary);
  font-size: 12px;
  font-weight: 600;
}

.recent-list li {
  padding: 9px 10px;
  border: 1px solid transparent;
  transition: background-color 0.16s ease, border-color 0.16s ease;
}

.recent-list li:hover {
  background: #f2f8f6;
  border-color: #ddebe7;
}

.hint {
  padding: 12px 14px;
  border-radius: 10px;
  background: #fbf9f4;
  border: 1px solid var(--jp-border);
}

@media (max-width: 768px) {
  .hero {
    flex-direction: column;
    align-items: stretch;
    padding: 18px 20px;
    gap: 12px;
  }

  .hero-copy {
    flex: none;
  }

  .hero-title {
    font-size: 20px;
    line-height: 1.35;
  }

  .hero-actions {
    margin-top: 0;
  }

  .flow-card-body {
    align-items: flex-start;
  }

  .flow-arrow {
    display: none;
  }
}
</style>
