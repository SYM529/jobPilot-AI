<script setup lang="ts">
/**
 * 复核任务详情（E.20-H / E.20-H-R）。
 *
 * 族最新版本使用服务端 currentOfFamily() 的实时口径（DetailView.familyLatestVersionNo，
 * 排除软删）；前端不做"是否过期"的推断——只把 referenced 版本号与族最新版本号
 * 并列展示，判断留给用户。旧实现（前端对 getClaim().versions 取 max）已被替换：
 * findByFamily 返回含软删行，max 可能与服务端当前版本不一致。
 */
import { computed, onMounted, ref } from 'vue'
import { useRoute } from 'vue-router'

import { ApiError } from '../api/errors'
import { getReview, submitReview, type ReviewConclusion, type ReviewDetail } from '../api/reviews'
import { useIsNarrow } from '../composables/useIsNarrow'

const route = useRoute()
/** 窄屏时 el-descriptions 降为单列，避免标签被挤成竖排。 */
const isNarrow = useIsNarrow()
const taskId = ref<number | null>(null)

const detail = ref<ReviewDetail | null>(null)
const loading = ref(false)
const error = ref<string | null>(null)

const submitting = ref(false)
const submitError = ref<string | null>(null)
const conclusion = ref<ReviewConclusion>('reviewed')
const note = ref('')

const STATUS_TEXT: Record<string, string> = {
  pending: '待复核',
  reviewed: '已复核',
  needs_update: '需要更新'
}

const isOpen = computed(() => detail.value?.task.status === 'pending')

const familyVersionText = computed<string>(() => {
  const latest = detail.value?.familyLatestVersionNo
  if (latest === null || latest === undefined) return '族最新版本不可用'
  return `族最新 v${latest} · 本任务引用 v${detail.value?.task.claimVersionNo ?? '—'}`
})

function statusText(status: string): string {
  return STATUS_TEXT[status] ?? status
}

function describeError(caught: unknown, fallback: string): string {
  return caught instanceof ApiError ? caught.toDisplayText() : fallback
}

async function load(): Promise<void> {
  if (taskId.value === null) return
  loading.value = true
  error.value = null
  try {
    // familyLatestVersionNo 由服务端 currentOfFamily() 提供（含在详情响应内），
    // 不再单独调 getClaim——加载失败提示也随之简化。
    detail.value = await getReview(taskId.value)
  } catch (caught) {
    error.value = describeError(caught, '复核任务加载失败')
    detail.value = null
  } finally {
    loading.value = false
  }
}

async function onSubmit(): Promise<void> {
  if (taskId.value === null || detail.value === null || submitting.value) return
  submitting.value = true
  submitError.value = null
  try {
    const updated = await submitReview(taskId.value, conclusion.value, note.value)
    // 只有真实 200 才刷新本地状态；不伪造"已复核"。
    detail.value = updated
    note.value = ''
    await load()
  } catch (caught) {
    if (caught instanceof ApiError && caught.code === 40906) {
      // E.20-H-R 检查项 C：冲突不是成功——刷新任务与历史（load 不重置 note，
      // 用户尚未提交的说明保留），展示最新 revision 后由用户确认再次提交；
      // 不自动重复提交。
      await load()
      submitError.value =
        '任务已被其他请求更新（已展示最新状态）。你的说明已保留，确认内容后可再次提交。'
    } else {
      submitError.value = describeError(caught, '提交失败')
    }
  } finally {
    submitting.value = false
  }
}

function formatTime(value: string | null): string {
  return value === null ? '—' : new Date(value).toLocaleString()
}

onMounted(() => {
  const raw = Number(route.params.taskId)
  if (Number.isInteger(raw) && raw > 0) {
    taskId.value = raw
    void load()
  } else {
    error.value = '无效的复核任务标识'
  }
})
</script>

<template>
  <section class="review-detail page">
    <el-alert v-if="error" type="error" :closable="false" show-icon :title="error" />

    <template v-if="detail">
      <header class="page-head">
        <h1 class="page-title">复核任务 #{{ detail.task.taskId }}</h1>
        <p class="page-sub">
          打开本页面只是<b>查看</b>；只有点击提交并收到成功响应，复核结论才会落库。
        </p>
      </header>

      <el-descriptions :column="isNarrow ? 1 : 2" border>
        <el-descriptions-item label="状态">{{ statusText(detail.task.status) }}</el-descriptions-item>
        <el-descriptions-item label="复核版本">
          <span class="mono">v{{ detail.task.revision }}</span>
        </el-descriptions-item>
        <el-descriptions-item label="事实版本">
          <router-link :to="`/claims?claimId=${detail.task.claimId}`" class="mono small">
            {{ detail.task.claimId }}
          </router-link>
          <span class="small">（v{{ detail.task.claimVersionNo }}）</span>
        </el-descriptions-item>
        <el-descriptions-item label="事实族">{{ detail.task.claimFamilyId }}</el-descriptions-item>
        <el-descriptions-item label="族版本口径">
          <span class="small">{{ familyVersionText }}</span>
        </el-descriptions-item>
        <el-descriptions-item label="申请">
          <router-link :to="`/applications/${detail.task.applicationId}`" class="mono small">
            #{{ detail.task.applicationId }}
          </router-link>
        </el-descriptions-item>
        <el-descriptions-item label="材料版本">
          <span class="small">v{{ detail.task.materialVersionNo }}
            <span class="subtle">（versionId {{ detail.task.applicationVersionId }}）</span></span>
        </el-descriptions-item>
        <el-descriptions-item label="创建时间">{{ formatTime(detail.task.createdAt) }}</el-descriptions-item>
      </el-descriptions>

      <el-divider content-position="left">提交复核结论</el-divider>
      <el-alert v-if="!isOpen" type="info" :closable="false"
        :title="`任务已完成（${statusText(detail.task.status)}）。再次复核请从事实影响面发起新任务；本页仅展示与补充历史。`" />
      <template v-else>
        <el-alert v-if="submitError" type="error" :closable="false" show-icon :title="submitError" />
        <el-form label-width="90px">
          <el-form-item label="结论">
            <el-radio-group v-model="conclusion" :disabled="submitting">
              <el-radio value="reviewed">已复核（看过）</el-radio>
              <el-radio value="needs_update">材料需要更新</el-radio>
            </el-radio-group>
          </el-form-item>
          <el-form-item label="说明">
            <el-input v-model="note" type="textarea" :rows="3" maxlength="1000"
              show-word-limit placeholder="可选；记录你查看后的判断依据" />
          </el-form-item>
          <el-form-item>
            <el-button type="primary" :loading="submitting" @click="onSubmit">
              提交结论
            </el-button>
            <span class="small subtle">提交中会禁用按钮；说明可以留空。</span>
          </el-form-item>
        </el-form>
      </template>

      <el-divider content-position="left">历史记录（只读，共 {{ detail.records.length }} 条）</el-divider>
      <el-empty v-if="detail.records.length === 0" description="尚无复核结论"
        :image-size="60" />
      <el-table v-else :data="detail.records" size="small" border>
        <el-table-column label="复核版本" width="90">
          <template #default="{ row }"><span class="mono">v{{ row.revision }}</span></template>
        </el-table-column>
        <el-table-column label="结论" width="120">
          <template #default="{ row }">{{ statusText(row.status) }}</template>
        </el-table-column>
        <el-table-column label="说明" min-width="200">
          <template #default="{ row }">{{ row.note ?? '—' }}</template>
        </el-table-column>
        <el-table-column label="复核人" width="110">
          <template #default="{ row }"><span class="mono small">u{{ row.reviewedBy }}</span></template>
        </el-table-column>
        <el-table-column label="时间" width="170">
          <template #default="{ row }">{{ formatTime(row.createdAt) }}</template>
        </el-table-column>
      </el-table>
    </template>

    <el-empty v-else-if="!loading && !error" description="加载中或任务不存在" />
  </section>
</template>

<style scoped>
.review-detail {
  display: flex;
  flex-direction: column;
  gap: 12px;
}
</style>
