/**
 * 简历事实抽取 API 客户端（E.5-C）。
 *
 * 诚实边界：
 * - 任务摘要带 modelStatus / realModel，前端必须明示"规则基线抽取（非大模型），
 *   真实模型 NOT_CONFIGURED"，不得把规则抽取渲染成 AI 大模型能力；
 * - 被校验层拒绝的候选（rejected）没有创建事实，展示为"无可靠原文证据"；
 * - 只有真实 200 才更新状态，不做本地假装成功；
 * - 运行中的任务防重复提交（409 40907 由调用方提示）。
 */

import { request } from './http'

/** 证据定位四要素（与后端 locator JSON 键一致）。 */
export interface ExtractionLocator {
  page: number | null
  paragraph: number
  charStart: number
  charEnd: number
}

/** 已创建的候选事实（needs_review，待人工审核）。 */
export interface CreatedFactView {
  claimId: string
  claimFamilyId: string
  claimType: string
  claimText: string
  verificationStatus: string
  evidenceId: string
  evidenceText: string
  locator: ExtractionLocator | null
}

/** 被拒绝的候选（无可靠原文证据，未入库）。 */
export interface RejectedCandidateView {
  category: string | null
  factText: string | null
  evidenceText: string | null
  reason: string
}

/** 成功摘要（E.5-E 增加质量统计字段：输入长度与通过校验数）。 */
export interface ExtractionSummary {
  extractorVersion: string
  modelStatus: string
  realModel: boolean
  inputTextLength: number
  candidateCount: number
  validCount: number
  createdCount: number
  duplicateSkippedCount: number
  batchDuplicateCount: number
  rejected: RejectedCandidateView[]
  created: CreatedFactView[]
}

/** 抽取任务。 */
export interface ExtractionTask {
  taskId: string
  resumeId: number
  resumeVersionId: number
  status: 'RUNNING' | 'SUCCEEDED' | 'FAILED'
  failureReason: string | null
  retryCount: number
  maxFailedRetries: number
  createdAt: string
  finishedAt: string | null
  summary: ExtractionSummary | null
}

/** 启动抽取（同步执行，返回终态任务）。 */
export async function startFactExtraction(
  resumeId: number,
  versionId: number
): Promise<ExtractionTask> {
  return request<ExtractionTask>({
    method: 'post',
    url: `/resumes/${resumeId}/versions/${versionId}/fact-extraction`
  })
}

/** 查询该版本最新任务。 */
export async function getLatestFactExtraction(
  resumeId: number,
  versionId: number
): Promise<ExtractionTask> {
  return request<ExtractionTask>({
    method: 'get',
    url: `/resumes/${resumeId}/versions/${versionId}/fact-extraction/latest`
  })
}

/** 查询该版本任务历史（新→旧）。 */
export async function listFactExtractionTasks(
  resumeId: number,
  versionId: number
): Promise<ExtractionTask[]> {
  return request<ExtractionTask[]>({
    method: 'get',
    url: `/resumes/${resumeId}/versions/${versionId}/fact-extraction/tasks`
  })
}

/** 重试失败任务。 */
export async function retryFactExtraction(taskId: string): Promise<ExtractionTask> {
  return request<ExtractionTask>({
    method: 'post',
    url: `/fact-extraction-tasks/${encodeURIComponent(taskId)}/retry`
  })
}

// ------------------------------------------------------------------
// E.5-E：抽取质量统计（透明计数，非准确率）
// ------------------------------------------------------------------

/** 按抽取器版本的累计计数（候选 = 通过校验 + 拒绝；通过校验 = 创建 + 去重跳过）。 */
export interface ExtractorStats {
  extractorVersion: string
  taskCount: number
  candidateCount: number
  validCount: number
  rejectedCount: number
  createdCount: number
}

/** 质量统计（只覆盖当前内存中的任务历史，重启丢失）。 */
export interface ExtractionStats {
  taskCount: number
  succeededCount: number
  failedCount: number
  retryFailures: number
  byExtractor: ExtractorStats[]
}

/** 查询抽取质量统计（口径如实：内存历史，透明计数）。 */
export async function getExtractionStats(): Promise<ExtractionStats> {
  return request<ExtractionStats>({ method: 'get', url: '/fact-extraction-tasks/stats' })
}

/** 失败原因的展示文案（如实说明，不美化）。 */
export function failureReasonText(reason: string): string {
  const map: Record<string, string> = {
    not_configured: '真实 AI 模型未接入（NOT_CONFIGURED）：内部抽取密钥未配置',
    extractor_unauthenticated: '内部服务鉴权被拒（签名/密钥配置问题）',
    ai_unavailable: '内部 AI 服务不可达或超时',
    ai_invalid_response: '内部 AI 服务响应结构异常',
    invalid_resume_text: '简历文本不合法',
    resume_text_empty: '简历文本为空',
    internal_error: '服务内部错误（事务已回滚，未产生半成品事实）'
  }
  return map[reason] ?? `抽取失败：${reason}`
}
