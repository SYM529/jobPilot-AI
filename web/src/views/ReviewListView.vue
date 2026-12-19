<script setup lang="ts">
/**
 * 人工复核任务列表（E.20-H）。
 *
 * 数据全部来自后端真实状态；"打开此页"不等于"已复核"——
 * 页面只展示 pending / reviewed / needs_update，不做任何状态推断。
 */
import { onMounted, ref } from 'vue'

import { ApiError } from '../api/errors'
import { listReviews, type ReviewPage, type ReviewTask } from '../api/reviews'

/** 状态筛选与文案（pending = 待复核，其余为已给出的结论）。 */
const STATUS_OPTIONS = [
  { value: 'pending', label: '待复核' },
  { value: 'reviewed', label: '已复核' },
  { value: 'needs_update', label: '需要更新' }
] as const

const statusFilter = ref<'pending' | 'reviewed' | 'needs_update' | null>(null)
const page = ref(1)
const pageSize = 20
const data = ref<ReviewPage | null>(null)
const loading = ref(false)
const error = ref<string | null>(null)

const STATUS_TEXT: Record<string, string> = {
  pending: '待复核',
  reviewed: '已复核',
  needs_update: '需要更新'
}

const STATUS_TAG_TYPE: Record<string, 'warning' | 'success' | 'primary'> = {
  pending: 'warning',
  reviewed: 'success',
  needs_update: 'primary'
}

function statusText(status: string): string {
  return STATUS_TEXT[status] ?? status
}

function statusTagType(status: string): 'warning' | 'success' | 'primary' {
  return STATUS_TAG_TYPE[status] ?? 'warning'
}

function describeError(error: unknown): string {
  return error instanceof ApiError ? error.toDisplayText() : '复核任务加载失败'
}

async function load(): Promise<void> {
  loading.value = true
  error.value = null
  try {
    data.value = await listReviews(statusFilter.value, page.value, pageSize)
  } catch (caught) {
    error.value = describeError(caught)
    data.value = null
  } finally {
    loading.value = false
  }
}

function switchStatus(value: 'all' | 'pending' | 'reviewed' | 'needs_update'): void {
  statusFilter.value = value === 'all' ? null : value
  page.value = 1
  void load()
}

function switchPage(value: number): void {
  page.value = value
  void load()
}

function formatTime(value: string): string {
  return new Date(value).toLocaleString()
}

onMounted(() => {
  void load()
})
</script>

<template>
  <section class="reviews page">
    <header class="page-head">
      <h1 class="page-title">人工复核</h1>
      <p class="page-sub">
        这里汇总所有需要人工查看的材料复核任务。任务由事实影响面发起；
        “已复核”只表示看过，不代表材料已更新。
      </p>
    </header>

    <div class="toolbar">
      <el-radio-group :model-value="statusFilter ?? 'all'" @update:model-value="switchStatus">
        <el-radio-button value="all">全部</el-radio-button>
        <el-radio-button v-for="option in STATUS_OPTIONS" :key="option.value"
          :value="option.value">
          {{ option.label }}
        </el-radio-button>
      </el-radio-group>
      <el-button :loading="loading" @click="load">刷新</el-button>
    </div>

    <el-alert v-if="error" type="error" :closable="false" show-icon :title="error" />

    <el-table v-else-if="data && data.items.length > 0" :data="data.items"
      v-loading="loading" border>
      <el-table-column label="任务" width="90">
        <template #default="{ row }">
          <router-link :to="`/reviews/${row.taskId}`" class="mono">#{{ row.taskId }}</router-link>
        </template>
      </el-table-column>
      <el-table-column label="状态" width="110">
        <template #default="{ row }">
          <el-tag size="small" :type="statusTagType(row.status)" effect="plain">
            {{ statusText(row.status) }}
          </el-tag>
        </template>
      </el-table-column>
      <el-table-column label="事实版本" min-width="150">
        <template #default="{ row }" class="mono small">
          <span class="mono small">{{ row.claimId }}</span>
          <br />
          <span class="small subtle">v{{ row.claimVersionNo }} · 族 {{ row.claimFamilyId }}</span>
        </template>
      </el-table-column>
      <el-table-column label="申请 / 材料版本" min-width="140">
        <template #default="{ row }">
          <router-link :to="`/applications/${row.applicationId}`" class="mono small">
            #{{ row.applicationId }}
          </router-link>
          <br />
          <span class="small">材料 v{{ row.materialVersionNo }}</span>
        </template>
      </el-table-column>
      <el-table-column label="revision" width="90">
        <template #default="{ row }">
          <span class="mono">r{{ row.revision }}</span>
        </template>
      </el-table-column>
      <el-table-column label="创建时间" width="170">
        <template #default="{ row }">{{ formatTime(row.createdAt) }}</template>
      </el-table-column>
      <el-table-column label="最近说明" min-width="140">
        <template #default="{ row }">
          <span class="small">{{ row.note ?? '—' }}</span>
        </template>
      </el-table-column>
    </el-table>

    <el-empty v-else-if="data && data.items.length === 0 && !loading"
      description="没有符合条件的复核任务" />

    <div v-if="data && data.total > pageSize" class="pager">
      <el-pagination layout="prev, pager, next" :total="data.total"
        :page-size="pageSize" :current-page="page" @current-change="switchPage" />
    </div>
  </section>
</template>

<style scoped>
.reviews {
  display: flex;
  flex-direction: column;
  gap: 12px;
}

.toolbar {
  display: flex;
  align-items: center;
  gap: 12px;
  flex-wrap: wrap;
}

.pager {
  display: flex;
  justify-content: flex-end;
}
</style>
