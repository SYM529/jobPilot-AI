<script setup lang="ts">
import { computed, onMounted, ref } from 'vue'

import { ApiError } from '../api/errors'
import {
  approvalErrorText,
  approvalStatusLabels,
  approveVersion,
  auditActionLabels,
  listApprovalAudit,
  listApprovals,
  voidApproval,
  type ApprovalAuditEntry,
  type ApprovalView
} from '../api/approvals'
import { kindLabels, type ApplicationVersionView } from '../api/applications'
import { formatDateTime } from '../utils/datetime'

/**
 * 申请材料人工审批区域（E.6-D）。
 *
 * 真实链路：列表/批准/撤销/审计全部来自后端 API（E.6-C）。
 * 硬性边界：
 * - **无"消费审批"入口**：系统没有投递能力，消费没有真实动作，不得暴露；
 * - **无乐观更新**：只有服务器返回的记录才写入界面；失败保留原状态并给出错误；
 * - **可靠性如实标注**：以服务端 `persistence/reliable` 为准——
 *   内存模式（in_memory/false）醒目提示重启丢失；JDBC 模式（database/true）提示已落库；
 *   两种模式都明确"批准 ≠ 已投递"；
 * - 版本更新后旧审批不得授权新版本：以当前版本号与审批绑定版本号比较，
 *   在行内与顶部提示"已被 vN 取代"。
 */
const props = defineProps<{
  applicationId: number
  versions: ApplicationVersionView[]
  kind: string
  /**
   * 服务端当前版本指针（E15-4）：来自 GET /applications/{id}/current-versions。
   * 前端不得按最大 versionNo 自行推断"当前版本"——审批只允许对该指针指向的版本发起。
   * 为 null 表示该材料类型暂无当前版本（或指针尚未加载），此时禁止批准。
   */
  currentVersionId: number | null
  /** 服务端存储模式（memory / jdbc）：列表为空时用于判断是否展示内存警示。 */
  persistenceMode: string
}>()

/**
 * 审批状态发生变化时通知父组件（E.10-C / N-6）。
 *
 * <p>父组件的"版本列表审批状态列"与这里的列表是两个渲染位置，但只有一个真相源（后端）。
 * 因此这里只发"变了"的信号，父组件重新向后端拉取——不做跨组件的本地状态同步，
 * 避免刷新后与服务器不一致。
 */
const emit = defineEmits<{ changed: [] }>()

const approvals = ref<ApprovalView[]>([])
const loading = ref(false)
const loadError = ref<string | null>(null)
const actionNotice = ref<{ type: 'success' | 'error' | 'warning'; text: string } | null>(null)
/** 正在处理中的审批 id（0 = 正在批准当前版本），用于防重复点击。 */
const busyKey = ref<string | null>(null)

const auditVisible = ref(false)
const auditLoading = ref(false)
const auditEntries = ref<ApprovalAuditEntry[]>([])
const auditFor = ref<ApprovalView | null>(null)

/**
 * 当前材料类型的"当前版本"（E15-4：只认服务端下发的当前版本指针）。
 *
 * 历史实现按该 kind 最大 versionNo 推断，属于前端自行判断；现改为在版本列表中
 * 按服务端 currentVersionId 精确取行。指针指向的版本若不在已加载列表中，
 * 返回 null 并禁用批准（不猜测、不回退到"最大版本号"）。
 */
const currentVersion = computed<ApplicationVersionView | null>(() => {
  if (props.currentVersionId === null) return null
  return props.versions.find((item) => item.id === props.currentVersionId) ?? null
})

/** 当前版本已存在的有效批准（若有则批准按钮禁用/隐藏）。 */
const activeForCurrent = computed<ApprovalView | null>(() => {
  if (!currentVersion.value) return null
  return (
    approvals.value.find(
      (item) =>
        item.status === 'approved' && item.applicationVersionId === currentVersion.value!.id
    ) ?? null
  )
})

/** 当前版本正文为空白（含仅空白字符）：没有可批准的材料内容，禁用批准按钮并提示。 */
const currentContentBlank = computed(() => {
  const version = currentVersion.value
  return version !== null && (version.content ?? '').trim().length === 0
})

/** 存在被当前版本取代的旧批准 → 顶部提示。 */
const supersededActive = computed(() =>
  approvals.value.filter(
    (item) =>
      item.status === 'approved' &&
      currentVersion.value !== null &&
      item.contentType === props.kind &&
      item.versionNo < currentVersion.value.versionNo
  )
)

/**
 * 可靠性标识：有记录时以服务端返回为准；列表为空时按服务端存储模式判断。
 */
const persistenceInMemory = computed(() => {
  if (approvals.value.length === 0) return props.persistenceMode !== 'jdbc'
  return approvals.value.some((item) => item.persistence === 'in_memory')
})
const unreliable = computed(() => {
  if (approvals.value.length === 0) return props.persistenceMode !== 'jdbc'
  return approvals.value.some((item) => item.reliable === false)
})

async function load(): Promise<void> {
  loading.value = true
  loadError.value = null
  try {
    approvals.value = await listApprovals(props.applicationId)
  } catch (error) {
    // 失败不改变已有列表（不猜测、不清空成"没有审批"）
    loadError.value = error instanceof ApiError ? error.toDisplayText() : '审批列表加载失败'
  } finally {
    loading.value = false
  }
}

onMounted(load)

async function approveCurrent(): Promise<void> {
  if (!currentVersion.value || busyKey.value !== null) return
  if (activeForCurrent.value) return
  busyKey.value = 'approve'
  actionNotice.value = null
  try {
    // 只有服务器返回的记录才算成功（不做乐观更新）
    const created = await approveVersion(props.applicationId, currentVersion.value.id)
    actionNotice.value = {
      type: 'success',
      text: `已批准 v${created.versionNo}（${kindLabels[created.contentType] ?? created.contentType}）。`
        + (created.persistence === 'in_memory'
          ? '注意：批准不等于已投递，且记录保存在服务内存中。'
          : '审批记录已持久化到数据库；批准不等于已投递。')
    }
    await load()
    emit('changed')
  } catch (error) {
    actionNotice.value = {
      type: 'error',
      text: error instanceof ApiError ? approvalErrorText(error) : '批准失败，请稍后重试'
    }
  } finally {
    busyKey.value = null
  }
}

async function revoke(item: ApprovalView): Promise<void> {
  if (busyKey.value !== null) return
  busyKey.value = `void-${item.id}`
  actionNotice.value = null
  try {
    await voidApproval(item.id)
    actionNotice.value = { type: 'success', text: `已撤销 v${item.versionNo} 的批准` }
    await load()
    emit('changed')
  } catch (error) {
    actionNotice.value = {
      type: 'error',
      text: error instanceof ApiError ? approvalErrorText(error) : '撤销失败，请稍后重试'
    }
  } finally {
    busyKey.value = null
  }
}

async function openAudit(item: ApprovalView): Promise<void> {
  auditFor.value = item
  auditVisible.value = true
  auditLoading.value = true
  auditEntries.value = []
  try {
    auditEntries.value = await listApprovalAudit(item.id)
  } catch (error) {
    actionNotice.value = {
      type: 'error',
      text: error instanceof ApiError ? error.toDisplayText() : '审计记录加载失败'
    }
  } finally {
    auditLoading.value = false
  }
}

function isCurrent(item: ApprovalView): boolean {
  if (!currentVersion.value) return false
  // E15-4：按服务端当前版本指针的 id 精确比对，不靠 versionNo 推断
  return item.applicationVersionId === currentVersion.value.id
}

function hashPrefix(hash: string | null): string {
  return hash ? `${hash.slice(0, 12)}…` : '—'
}
</script>

<template>
  <el-card shadow="never" class="page-card">
    <template #header>
      <div class="card-head">
        <span>人工审批（当前材料类型：{{ kindLabels[kind] ?? kind }}）</span>
        <div class="head-actions">
          <el-button size="small" :loading="loading" @click="load">刷新</el-button>
          <el-button
            type="primary"
            size="small"
            :disabled="currentVersion === null || activeForCurrent !== null || currentContentBlank || busyKey !== null"
            :loading="busyKey === 'approve'"
            @click="approveCurrent"
          >
            批准当前版本{{ currentVersion ? ` v${currentVersion.versionNo}` : '' }}
          </el-button>
        </div>
      </div>
    </template>

    <!-- 可靠性提示（服务端 persistence=in_memory / reliable=false 时展示） -->
    <el-alert
      v-if="persistenceInMemory || unreliable"
      type="warning"
      :closable="false"
      show-icon
      title="当前审批未持久化：只保存在服务进程内存中"
    >
      <ul class="risk-list">
        <li>审批记录与审计日志均未落库：<b>服务重启后可能全部丢失</b>（当前为内存存储模式）。</li>
        <li>当前批准<b>不能作为真实投递的可靠授权依据</b>，本系统也不具备投递能力。</li>
        <li><b>批准不等于已投递</b>：批准只记录"你同意这份材料"，不会发送到任何平台。</li>
      </ul>
    </el-alert>

    <el-alert
      v-if="supersededActive.length > 0"
      class="mt8"
      type="warning"
      :closable="false"
      show-icon
      :title="`有 ${supersededActive.length} 条批准已绑定在旧版本上`"
      description="材料更新后，旧审批不能授权新版本——请在确认新内容后重新批准当前版本。"
    />

    <el-alert
      v-if="currentContentBlank"
      class="mt8"
      type="warning"
      :closable="false"
      show-icon
      title="当前版本正文为空，不能批准"
      description="请先生成草稿或填写正文并保存为新版本，再对当前版本发起批准。"
    />

    <el-alert
      v-if="loadError"
      class="mt8"
      type="error"
      :closable="false"
      show-icon
      title="审批列表加载失败"
      :description="loadError"
    />

    <el-alert
      v-if="actionNotice"
      class="mt8"
      :type="actionNotice.type"
      :closable="false"
      show-icon
      :title="actionNotice.text"
    />

    <p class="hint mt8">
      当前版本（服务端指针给定，非前端推断）：
      <template v-if="currentVersion">
        v{{ currentVersion.versionNo }}（{{ kindLabels[currentVersion.kind] ?? currentVersion.kind }}）·
        版本 ID #{{ currentVersion.id }} · 哈希 {{ currentVersion.contentHash.slice(0, 12) }}…
      </template>
      <template v-else>该材料类型还没有服务端确认的当前版本，无法审批</template>
    </p>

    <div v-loading="loading" class="mt8">
      <!-- 加载失败时不得伪装成"没有审批"（E.6-E）：错误由上方 alert 呈现，此处不渲染空态 -->
      <el-empty v-if="approvals.length === 0 && !loadError && !loading" description="还没有审批记录">
        <p class="hint">
          你可以对当前版本发起人工批准；审批只记录你的确认，不会触发任何投递或发送。
        </p>
      </el-empty>
      <el-table v-else :data="approvals" size="small" border>
        <el-table-column label="材料类型" width="110">
          <template #default="{ row }">
            {{ kindLabels[row.contentType] ?? row.contentType }}
          </template>
        </el-table-column>
        <el-table-column label="绑定版本" width="150">
          <template #default="{ row }">
            v{{ row.versionNo }}
            <el-tag v-if="isCurrent(row)" size="small" type="success" class="ml4">当前</el-tag>
            <el-tag v-else size="small" type="info" class="ml4">旧版本</el-tag>
          </template>
        </el-table-column>
        <el-table-column label="状态" width="100">
          <template #default="{ row }">
            <el-tag
              size="small"
              :type="row.status === 'approved' ? 'success' : row.status === 'consumed' ? 'warning' : 'info'"
            >
              {{ approvalStatusLabels[row.status] ?? row.status }}
            </el-tag>
          </template>
        </el-table-column>
        <el-table-column label="内容哈希" width="150">
          <template #default="{ row }">{{ hashPrefix(row.contentHash) }}</template>
        </el-table-column>
        <el-table-column label="有效期" width="180">
          <template #default="{ row }">{{ row.expiresAt ? formatDateTime(row.expiresAt) : '不自动过期' }}</template>
        </el-table-column>
        <el-table-column label="批准时间" width="200">
          <template #default="{ row }">{{ formatDateTime(row.approvedAt) }}</template>
        </el-table-column>
        <el-table-column label="可授权当前内容？" min-width="170">
          <template #default="{ row }">
            <template v-if="row.status !== 'approved'">—（非有效批准）</template>
            <template v-else-if="isCurrent(row)">是（与当前版本一致）</template>
            <template v-else>否：已被当前版本取代</template>
          </template>
        </el-table-column>
        <el-table-column label="操作" width="170">
          <template #default="{ row }">
            <el-button size="small" link type="primary" @click="openAudit(row)">审计</el-button>
            <el-button
              v-if="row.status === 'approved'"
              size="small"
              link
              type="danger"
              :disabled="busyKey !== null"
              :loading="busyKey === `void-${row.id}`"
              @click="revoke(row)"
            >
              撤销
            </el-button>
          </template>
        </el-table-column>
      </el-table>
    </div>

    <el-dialog v-model="auditVisible" title="审批审计轨迹" width="720px">
      <p class="hint" v-if="auditFor">
        审批 #{{ auditFor.id }} · 绑定 v{{ auditFor.versionNo }} · 哈希
        {{ hashPrefix(auditFor.contentHash) }}（仅展示公开字段，不含材料正文）
      </p>
      <div v-loading="auditLoading">
        <el-table v-if="auditEntries.length > 0" :data="auditEntries" size="small" border>
          <el-table-column prop="sequence" label="序号" width="70" />
          <el-table-column label="动作" width="120">
            <template #default="{ row }">{{ auditActionLabels[row.action] ?? row.action }}</template>
          </el-table-column>
          <el-table-column label="时间" width="200">
            <template #default="{ row }">{{ formatDateTime(row.at) }}</template>
          </el-table-column>
          <el-table-column label="原因" min-width="160">
            <template #default="{ row }">{{ row.reason ?? '—' }}</template>
          </el-table-column>
          <el-table-column label="内容哈希" width="140">
            <template #default="{ row }">{{ hashPrefix(row.contentHash) }}</template>
          </el-table-column>
        </el-table>
        <el-empty v-else-if="!auditLoading" description="没有审计记录" />
      </div>
    </el-dialog>
  </el-card>
</template>

<style scoped>
.page-card {
  width: 100%;
}

.card-head {
  display: flex;
  justify-content: space-between;
  align-items: center;
  gap: 8px;
}

.head-actions {
  display: flex;
  gap: 8px;
}

.risk-list {
  margin: 6px 0 0;
  padding-left: 18px;
  font-size: 12px;
  line-height: 1.7;
}

.hint {
  margin: 0;
  font-size: 12px;
  color: var(--el-text-color-secondary);
}

.mt8 {
  margin-top: 8px;
}

.ml4 {
  margin-left: 4px;
}
</style>
