<script setup lang="ts">
import { computed, onMounted, ref, watch } from 'vue'

import { ApiError } from '../api/errors'
import {
  getVersionVerification,
  kindLabels,
  semanticModeText,
  semanticStatusText,
  semanticTagType,
  verificationStatusText,
  verificationTagType,
  type VerificationIssue,
  type VerificationReport
} from '../api/applications'
import { formatDateTime } from '../utils/datetime'

/**
 * 材料核验面板（Verifier 三态，只读）。
 *
 * <p>真实链路：调用 `GET /applications/{id}/versions/{versionId}/verification`，
 * 不做本地推断；报告不持久化，正文或事实变化后需要重新核验。
 *
 * <p>诚实边界：
 * - 三态只决定"是否需要人工审核/重新生成"，不等于审批结论；
 * - 语义审查可能处于 STRUCTURAL_ONLY（LLM 未接入），面板如实展示模式与说明；
 * - 失败时展示服务端真实错误，不伪装成"没有发现问题"。
 */
const props = defineProps<{
  applicationId: number
  versionId: number
  versionNo: number
  kind: string
}>()

const report = ref<VerificationReport | null>(null)
const loading = ref(false)
const error = ref<string | null>(null)

async function load(): Promise<void> {
  loading.value = true
  error.value = null
  try {
    report.value = await getVersionVerification(props.applicationId, props.versionId)
  } catch (err) {
    report.value = null
    error.value = err instanceof ApiError ? err.toDisplayText() : '核验失败，请稍后重试'
  } finally {
    loading.value = false
  }
}

onMounted(() => {
  void load()
})

watch(
  () => props.versionId,
  () => {
    void load()
  }
)

const hasProgramIssues = computed(() => {
  const check = report.value?.programCheck
  if (!check) return false
  return (
    check.errors.length > 0 ||
    check.warnings.length > 0 ||
    check.unverifiedTokens.length > 0
  )
})

const semanticIssues = computed<VerificationIssue[]>(
  () => report.value?.semanticReview.issues ?? []
)

function statusAlertType(status: string): 'success' | 'warning' | 'error' {
  if (status === 'passed') return 'success'
  if (status === 'needs_review') return 'warning'
  return 'error'
}

function statusDescription(status: string): string {
  if (status === 'passed') {
    return '程序检查无阻断错误，语义审查无必须修复项，且没有无引用事实行。'
  }
  if (status === 'needs_review') {
    return '存在无法自动确认的内容（无引用事实行 / 占位 / 语义不确定），请人工核对后再审批。'
  }
  return '存在可证实的错误（引用失效、原文被改写、数字不一致等），建议重新生成或修正后再次核验。'
}
</script>

<template>
  <div class="vp">
    <div class="vp-head">
      <div class="vp-head-left">
        <el-tag v-if="report" size="small" :type="verificationTagType(report.status)">
          {{ verificationStatusText(report.status) }}
        </el-tag>
        <el-tag v-else size="small" type="info">未核验</el-tag>
        <span class="vp-meta">
          v{{ versionNo }} · {{ kindLabels[kind] ?? kind }}
          <template v-if="report">
            · 内容哈希 {{ report.contentHash.slice(0, 16) }}… · 核验时间 {{ formatDateTime(report.verifiedAt) }}
          </template>
        </span>
      </div>
      <el-button size="small" :loading="loading" @click="load">重新核验</el-button>
    </div>

    <div v-loading="loading" class="vp-body">
      <el-alert v-if="error" type="error" :closable="false" show-icon
        title="核验失败" :description="error" />

      <template v-else-if="report">
        <el-alert :type="statusAlertType(report.status)" :closable="false" show-icon
          :title="verificationStatusText(report.status)"
          :description="statusDescription(report.status)" />

        <h4 class="vp-title">程序检查（确定性代码）</h4>
        <el-empty v-if="!hasProgramIssues" :image-size="40"
          description="程序检查未发现问题" />
        <template v-else>
          <div v-if="report.programCheck.errors.length" class="vp-group vp-error">
            <p class="vp-group-title">阻断性错误（{{ report.programCheck.errors.length }}）</p>
            <ul class="vp-list">
              <li v-for="(item, index) in report.programCheck.errors" :key="`err-${index}`">
                {{ item }}
              </li>
            </ul>
          </div>
          <div v-if="report.programCheck.warnings.length" class="vp-group vp-warning">
            <p class="vp-group-title">提示（{{ report.programCheck.warnings.length }}）</p>
            <ul class="vp-list">
              <li v-for="(item, index) in report.programCheck.warnings" :key="`warn-${index}`">
                {{ item }}
              </li>
            </ul>
          </div>
          <div v-if="report.programCheck.unverifiedTokens.length" class="vp-group vp-warning">
            <p class="vp-group-title">
              无引用事实行（{{ report.programCheck.unverifiedTokens.length }}）
            </p>
            <ul class="vp-list">
              <li v-for="(item, index) in report.programCheck.unverifiedTokens"
                :key="`unv-${index}`">{{ item }}</li>
            </ul>
          </div>
        </template>

        <h4 class="vp-title">语义审查</h4>
        <div class="vp-semantic-head">
          <el-tag size="small" :type="semanticTagType(report.semanticReview.status)">
            {{ semanticStatusText(report.semanticReview.status) }}
          </el-tag>
          <span class="vp-meta">{{ semanticModeText(report.semanticReview.mode) }}</span>
        </div>
        <p class="vp-note">{{ report.semanticReview.note }}</p>
        <el-table v-if="semanticIssues.length" :data="semanticIssues" size="small" border>
          <el-table-column prop="location" label="位置" width="120" />
          <el-table-column prop="problem" label="问题" min-width="220" />
          <el-table-column prop="severity" label="严重度" width="110" />
          <el-table-column prop="fix" label="建议修复" min-width="200" />
        </el-table>

        <p class="vp-boundary">
          核验按需计算、不持久化；正文或事实变化后需要重新核验。
          核验 ≠ 审批：passed 也不代表已批准或已投递。
        </p>
      </template>

      <el-empty v-else-if="!loading" :image-size="40" description="尚未核验" />
    </div>
  </div>
</template>

<style scoped>
.vp {
  border: 1px solid var(--el-border-color-lighter);
  border-radius: 4px;
  padding: 12px;
}

.vp-head {
  display: flex;
  justify-content: space-between;
  align-items: center;
  gap: 8px;
  flex-wrap: wrap;
  margin-bottom: 12px;
}

.vp-head-left {
  display: flex;
  align-items: center;
  gap: 8px;
  flex-wrap: wrap;
}

.vp-meta {
  font-size: 12px;
  color: var(--el-text-color-secondary);
  word-break: break-all;
}

.vp-body {
  min-height: 40px;
}

.vp-title {
  margin: 16px 0 8px;
  font-size: 13px;
  font-weight: 600;
}

.vp-group {
  margin-bottom: 10px;
  padding: 8px 10px;
  border-radius: 4px;
}

.vp-error {
  background: var(--el-color-danger-light-9);
}

.vp-warning {
  background: var(--el-color-warning-light-9);
}

.vp-group-title {
  margin: 0 0 6px;
  font-size: 12px;
  font-weight: 600;
}

.vp-list {
  margin: 0;
  padding-left: 18px;
  font-size: 12px;
  line-height: 1.7;
  word-break: break-word;
}

.vp-semantic-head {
  display: flex;
  align-items: center;
  gap: 8px;
  flex-wrap: wrap;
  margin-bottom: 6px;
}

.vp-note {
  margin: 0 0 10px;
  font-size: 12px;
  line-height: 1.7;
  color: var(--el-text-color-secondary);
}

.vp-boundary {
  margin: 12px 0 0;
  font-size: 12px;
  line-height: 1.7;
  color: var(--el-text-color-secondary);
}
</style>
