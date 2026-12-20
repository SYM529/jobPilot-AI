<script setup lang="ts">
import { computed, onMounted, ref } from 'vue'
import { useRouter, useRoute } from 'vue-router'

import { ApiError } from '../api/errors'
import { getAccessToken, refreshSession } from '../api/auth'
import { useAuthStore } from '../stores/auth'
import {
  causeLabels,
  completionSourceText,
  ensureApplicationForJob,
  getFollowUpReview,
  kindLabels,
  listApplications,
  listMaterialsOverview,
  materialApprovalTagType,
  materialApprovalText,
  statusLabels,
  type ApplicationSummary,
  type FollowUpReview,
  type MaterialOverview
} from '../api/applications'
import { listJobs, type JobSummary } from '../api/jobs'
import { formatDateTime } from '../utils/datetime'

/**
 * 申请工作台列表（E.6-A；E.15 / E15-1、E15-2 增加材料工作区维度）。
 *
 * 真实链路：申请列表来自 GET /applications；材料维度来自只读聚合
 * GET /materials/overview（职位名/公司、各材料类型当前版本号、当前审批状态）。
 * 两个数据源都来自后端，前端不编造：公司/职位名取不到时如实回退"职位 #id"，
 * 审批不存在显示为"未审批"，材料维度加载失败单独提示而不是伪装成空状态。
 *
 * E15-1：/materials 别名与 /applications 共用本组件；职位详情、匹配结果、
 * 申请详情均复用既有 by-job 幂等入口，不重复创建 Application。
 *
 * 诚实边界：不做虚假进度；内存版本历史限制在详情页提示；本系统无自动投递能力。
 */
const auth = useAuthStore()
const router = useRouter()
const route = useRoute()

type PageState = 'loading' | 'ready' | 'unauthenticated' | 'error'
const pageState = ref<PageState>('loading')
const pageError = ref<string | null>(null)

const applications = ref<ApplicationSummary[]>([])
const jobs = ref<JobSummary[]>([])
const overview = ref<MaterialOverview[]>([])
const overviewError = ref<string | null>(null)
const listLoading = ref(false)
const listError = ref<string | null>(null)

/** 跟进提醒 + 结果复盘（P1-5，只读派生）。 */
const followUp = ref<FollowUpReview | null>(null)
const followUpError = ref<string | null>(null)

/** 从职位页「创建申请」跳转而来：自动创建并跳详情（40908 时跳已有申请）。 */
const creating = ref(false)
const createNotice = ref<{ type: 'success' | 'error' | 'warning'; text: string } | null>(null)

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
    await Promise.all([loadList(), loadJobs()])
    await maybeCreateFromRoute()
  } catch (error) {
    pageState.value = 'error'
    pageError.value = error instanceof ApiError ? error.toDisplayText() : '身份加载失败'
  }
})

async function loadList(): Promise<void> {
  listLoading.value = true
  try {
    applications.value = await listApplications()
  } catch (error) {
    listError.value = error instanceof ApiError ? error.toDisplayText() : '申请列表加载失败'
  } finally {
    listLoading.value = false
  }
  await loadOverview()
  await loadFollowUp()
}

/** 跟进提醒与复盘：失败不影响申请列表，单独提示。 */
async function loadFollowUp(): Promise<void> {
  try {
    followUp.value = await getFollowUpReview()
    followUpError.value = null
  } catch (error) {
    followUpError.value = error instanceof ApiError ? error.toDisplayText() : '跟进提醒加载失败'
  }
}

/** 材料维度单独加载：失败不影响申请列表本身，也不伪装成"没有材料"。 */
async function loadOverview(): Promise<void> {
  try {
    overview.value = await listMaterialsOverview()
    overviewError.value = null
  } catch (error) {
    overviewError.value =
      error instanceof ApiError ? error.toDisplayText() : '材料维度加载失败'
  }
}

async function loadJobs(): Promise<void> {
  try {
    jobs.value = (await listJobs({ pageSize: 100 })).items
  } catch {
    // 职位映射失败不影响列表本身；名称列仍有后端 overview 与 jobId 兜底
  }
}

/**
 * E15-1：遗留 ?createJobId= 参数（历史创建入口）统一走 by-job 幂等取用。
 *
 * 不再调用 POST /applications 重复创建；userId 由认证上下文决定，
 * 材料由用户在详情内主动生成。resumeVersionId / matchId 参数不再透传——
 * by-job 入口的既有语义就是"创建空草稿或复用既有申请"，版本/匹配由生成准入裁决。
 */
async function maybeCreateFromRoute(): Promise<void> {
  const raw = route.query.createJobId
  const jobId = typeof raw === 'string' && /^\d+$/.test(raw) ? Number(raw) : null
  if (jobId === null) return
  creating.value = true
  try {
    const ensured = await ensureApplicationForJob(jobId)
    router.replace({ path: `/applications/${ensured.applicationId}` })
  } catch (error) {
    createNotice.value = {
      type: 'error',
      text: error instanceof ApiError ? error.toDisplayText() : '进入材料工作区失败'
    }
  } finally {
    creating.value = false
  }
}

function overviewOf(applicationId: number): MaterialOverview | null {
  return overview.value.find((item) => item.applicationId === applicationId) ?? null
}

/** 申请完成占比（已完成 / 申请总数）；分母为 0 时返回 null 不显示进度条。 */
const completedPct = computed(() => {
  const f = followUp.value
  return f && f.totalApplications > 0
    ? Math.round((f.completedCount / f.totalApplications) * 100) : null
})

/** 优先用后端 overview 的真实职位名/公司；取不到再用职位列表映射；最后如实回退 jobId。 */
const jobTitle = computed(() => (jobId: number): string => {
  const fromOverview = overview.value.find((item) => item.jobId === jobId)
  if (fromOverview && (fromOverview.company || fromOverview.jobTitle)) {
    return `${fromOverview.company ?? '（公司不可用）'} · ${fromOverview.jobTitle ?? '（职位名不可用）'}`
  }
  const job = jobs.value.find((item) => item.id === jobId)
  return job ? `${job.company} · ${job.title}` : `职位 #${jobId}`
})

function statusTag(value: string): 'success' | 'info' | 'warning' | 'danger' {
  if (value === 'completed') return 'success'
  if (value === 'drafted') return 'info'
  if (value === 'failed' || value === 'withdrawn') return 'danger'
  return 'warning'
}
</script>

<template>
  <section class="page">
    <header class="page-head">
      <h1 class="page-title">申请与材料</h1>
      <p class="page-sub">
        一个申请 = 职位 × 简历版本 × 申请材料版本。这里查看材料版本、审批状态与投递进展（用户自述）；
        本系统不自动投递，所有对外动作都需你本人审批与记录。
        <el-button link type="primary" size="small" @click="router.push('/jobs')">去职位管理</el-button>
      </p>
    </header>

    <el-card v-if="pageState === 'loading'" shadow="never" class="page-card">
      <el-skeleton :rows="3" animated />
    </el-card>

    <el-alert v-else-if="pageState === 'unauthenticated'" type="info" :closable="false" show-icon
      title="尚未登录" description="申请与材料属于个人数据，需要登录后访问。">
      <el-button type="primary" size="small" class="mt8"
        @click="router.push({ name: 'login', query: { redirect: '/applications' } })">去登录</el-button>
    </el-alert>

    <el-alert v-else-if="pageState === 'error'" type="error" :closable="false" show-icon
      title="加载失败" :description="pageError ?? undefined" />

    <template v-else>
      <el-alert v-if="createNotice" class="mb8" :type="createNotice.type" :closable="false"
        show-icon :title="createNotice.text" />
      <el-card shadow="never" class="page-card">
        <template #header>
          <div class="card-head">
            <span>跟进提醒与结果复盘（{{ followUp?.reminderCount ?? 0 }} 条提醒）</span>
            <el-button size="small" plain @click="loadFollowUp">刷新</el-button>
          </div>
        </template>
        <el-alert v-if="followUpError" type="warning" :closable="false" show-icon
          :title="followUpError" />
        <template v-else-if="followUp">
          <p class="hint">
            申请 {{ followUp.totalApplications }} · 进行中 {{ followUp.activeCount }} ·
            已完成 {{ followUp.completedCount }} · 失败 {{ followUp.failedCount }} ·
            已撤回 {{ followUp.withdrawnCount }}
          </p>
          <div class="flow-progress" v-if="completedPct !== null">
            <span>申请完成进度</span>
            <div class="flow-progress-bar">
              <span :style="{ width: completedPct + '%' }"></span>
            </div>
            <span>{{ completedPct }}%</span>
          </div>
          <p v-for="r in followUp.reminders" :key="r.applicationId + r.kind" class="hint">
            <el-tag size="small" :type="r.kind === 'action_required' ? 'danger' : 'warning'">
              {{ r.kind === 'action_required' ? '待处理' : '超期未更新' }}
            </el-tag>
            {{ r.jobTitle ?? ('职位 #' + r.jobId) }}{{ r.company ? '（' + r.company + '）' : '' }} ·
            {{ statusLabels[r.status] ?? r.status }} · {{ r.suggestion }}
            <el-button link type="primary" size="small"
              @click="router.push(`/applications/${r.applicationId}`)">看详情</el-button>
          </p>
          <el-empty v-if="followUp.reminderCount === 0" description="暂无需要跟进的申请"
            :image-size="60" />
          <p class="hint">{{ followUp.notice }}</p>
        </template>
      </el-card>
      <el-card shadow="never" class="page-card" v-loading="listLoading || creating">
        <template #header>
          <div class="card-head">
            <span>我的申请（{{ applications.length }}）</span>
            <el-button size="small" plain @click="loadList">刷新</el-button>
          </div>
        </template>
        <el-alert v-if="listError" type="error" :closable="false" show-icon :title="listError" />
        <el-alert v-if="overviewError" class="mt8" type="warning" :closable="false" show-icon
          title="材料维度加载失败，下列材料/审批列可能不是最新" :description="overviewError" />
        <el-empty v-if="applications.length === 0 && !listError"
          description="还没有申请。去职位管理页对某个职位点「创建申请」开始。" />
        <el-table v-else :data="applications" size="small" border>
          <el-table-column label="公司 · 职位" min-width="180">
            <template #default="{ row }">{{ jobTitle(row.jobId) }}</template>
          </el-table-column>
          <el-table-column label="关联简历版本" width="130">
            <template #default="{ row }">
              {{ row.resumeVersionId ? '版本 #' + row.resumeVersionId : '—（未绑定）' }}
            </template>
          </el-table-column>
          <el-table-column label="申请状态" width="110">
            <template #default="{ row }">
              <el-tag size="small" :type="statusTag(row.status)">
                {{ statusLabels[row.status] ?? row.status }}
              </el-tag>
            </template>
          </el-table-column>
          <!-- E15-2：材料类型 / 当前版本号（服务端当前版本指针，不按最大 versionNo 推断） -->
          <el-table-column label="材料类型 · 当前版本" min-width="210">
            <template #default="{ row }">
              <template v-if="overviewOf(row.id)?.materials.length">
                <div v-for="m in overviewOf(row.id)!.materials" :key="m.kind" class="material-row">
                  {{ kindLabels[m.kind] ?? m.kind }} · v{{ m.currentVersionNo }}
                  <span class="hint">
                    （{{ causeLabels[m.cause] ?? m.cause }}，共 {{ m.versionCount }} 版）
                  </span>
                </div>
              </template>
              <span v-else class="hint">—（暂无材料版本）</span>
            </template>
          </el-table-column>
          <!-- E15-9：审批状态按后端真实枚举展示，过期为展示派生信号 -->
          <el-table-column label="当前审批状态" min-width="150">
            <template #default="{ row }">
              <template v-if="overviewOf(row.id)?.materials.length">
                <div v-for="m in overviewOf(row.id)!.materials" :key="m.kind" class="material-row">
                  <el-tag size="small" :type="materialApprovalTagType(m)">
                    {{ materialApprovalText(m) }}
                  </el-tag>
                </div>
              </template>
              <span v-else class="hint">—</span>
            </template>
          </el-table-column>
          <!-- E16-2：投递记录（自述）——后端真实列值；null = 未记录投递，不编造 -->
          <el-table-column label="投递记录（自述）" width="200">
            <template #default="{ row }">
              <template v-if="overviewOf(row.id)?.appliedAt">
                {{ formatDateTime(overviewOf(row.id)!.appliedAt) }}
                <div class="hint">
                  {{ completionSourceText(overviewOf(row.id)!.completionSource) }}
                </div>
              </template>
              <span v-else class="hint">未记录投递</span>
            </template>
          </el-table-column>
          <el-table-column prop="updatedAt" label="最近更新" width="200">
            <template #default="{ row }">{{ formatDateTime(row.updatedAt) }}</template>
          </el-table-column>
          <el-table-column label="操作" width="90">
            <template #default="{ row }">
              <el-button size="small" link type="primary"
                @click="router.push(`/applications/${row.id}`)">详情</el-button>
            </template>
          </el-table-column>
        </el-table>
        <p class="hint mt8">
          "最近更新"为 applications 表真实字段；材料版本时间由后端按版本 createdAt 给出（无版本时为空），
          二者不互相伪装。审批状态取自审批记录真实枚举；"已过期"仅为展示派生提示，不是新增的数据库状态。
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

.flow-progress {
  display: flex;
  align-items: center;
  gap: 12px;
  margin: 4px 0 12px;
  font-size: 12.5px;
  color: var(--jp-text-muted);
}

.flow-progress-bar {
  flex: 1;
  max-width: 320px;
  height: 6px;
  border-radius: 999px;
  background: var(--jp-primary-soft);
  overflow: hidden;
}

.flow-progress-bar span {
  display: block;
  height: 100%;
  border-radius: 999px;
  background: var(--jp-primary);
  transition: width 0.3s ease;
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

.hint {
  color: var(--el-text-color-secondary);
  font-size: 12px;
}

.material-row {
  line-height: 1.9;
}

.mt8 {
  margin-top: 8px;
}

.mb8 {
  margin-bottom: 8px;
}
</style>
