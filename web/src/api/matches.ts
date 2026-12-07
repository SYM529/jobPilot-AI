/**
 * 匹配 API 客户端（E.4-A）。
 *
 * 边界：
 * - 身份由 http.ts 统一注入，本文件**不携带 userId**；
 * - 服务端返回什么就展示什么，不在前端计算分数、不本地补证据；
 * - 503 表示"匹配服务不可用"（未配置或 AI 不可达），**不得**当成"不匹配"展示。
 */

import { AI_REQUEST_TIMEOUT_MS, request } from './http'

/** 证据片段：简历摘录带偏移；用户陈述无锚点（offsets 为 null，追溯到 claim/evidence ID）。 */
export interface MatchEvidence {
  origin: string
  text: string
  startOffset: number | null
  endOffset: number | null
  claimId: string | null
  claimFamilyId: string | null
  evidenceId: string | null
  verificationStatus: string | null
  /** E.14：引用的是第几版事实（旧快照为 null）。 */
  claimVersionNo: number | null
  /** E.14：resume_parsed / user_provided / ai_extracted，用于区分来源口径。 */
  claimSourceType: string | null
}

/** 单条要求结果。 */
export interface MatchRequirement {
  requirementId: string
  category: string
  level: string
  rawText: string
  normalizedText: string
  verdict: string
  explanation: string
  reasonCode: string
  matchedKeywords: string[]
  missingKeywords: string[]
  evidence: MatchEvidence[]
}

/** 维度得分（score 为 null 表示该维度没有已评级条目）。 */
export interface MatchDimension {
  dimension: string
  score: number | null
  weight: number
  ratedCount: number
  totalCount: number
  matched: number
  partiallyMatched: number
  notMatched: number
  insufficient: number
  conflicting: number
  evidenceGapCount: number
}

/** 报告摘要（E.4-B）：分数之外必须并排呈现的事实。 */
export interface MatchReportSummary {
  totalRequirements: number
  evaluatedRequirements: number
  matchedCount: number
  partiallyMatchedCount: number
  notMatchedCount: number
  insufficientEvidenceCount: number
  conflictingEvidenceCount: number
  evidenceCoverage: number
  requiredCount: number
  requiredSatisfiedCount: number
}

/** 完整报告。 */
export interface MatchReport {
  reportVersion: string
  resumeId: number
  resumeVersionId: number
  resumeVersionNo: number
  jobId: number
  jobUpdatedAt: string
  jdTextHash: string | null
  weightConfigVersion: string
  modelVersion: string
  /** null 表示"没有可评估要求，无法计算"——不是 0 分。 */
  scoreTotal: number | null
  overallVerdict: string
  coverage: number
  summary: MatchReportSummary
  dimensions: MatchDimension[]
  requirements: MatchRequirement[]
  gaps: string[]
  recommendations: string[]
  evidenceSource: string
}

/** 详情（报告 + 记录元信息 + 展示名称）。 */
export interface MatchDetail {
  id: number
  jobId: number
  /** E.14：职位标题；取不到（已删除/不属于当前用户）时为 null。 */
  jobTitle: string | null
  resumeVersionId: number
  /** E.14：简历标题；取不到时为 null（不用 id 冒充标题）。 */
  resumeTitle: string | null
  createdAt: string
  report: MatchReport
}

/** 列表项。 */
export interface MatchSummary {
  id: number
  jobId: number
  /** E.14：职位标题（null = 取不到，界面回退显示 #id）。 */
  jobTitle: string | null
  /** E.14：简历 id（null = 取不到）。 */
  resumeId: number | null
  resumeVersionId: number
  /** E.14：版本号（null = 取不到，不从 id 推断）。 */
  resumeVersionNo: number | null
  /** E.14：简历标题（null = 取不到）。 */
  resumeTitle: string | null
  /** null 表示无法计算（不是 0 分）。 */
  scoreTotal: number | null
  verdict: string
  modelVersion: string
  weightConfigVersion: string
  createdAt: string
}

/** 分页包络（api-convention §6）。 */
export interface MatchPage {
  items: MatchSummary[]
  page: number
  pageSize: number
  total: number
  totalPages: number
}

/** 新建匹配请求体：只含资源 id，不含 userId。 */
export interface MatchCreatePayload {
  resumeId: number
  resumeVersionId: number
  jobId: number
}

/** 发起匹配（POST /api/v1/matches）。 */
export function createMatch(payload: MatchCreatePayload): Promise<MatchDetail> {
  return request<MatchDetail>({
    url: '/matches',
    method: 'post',
    data: payload,
    timeout: AI_REQUEST_TIMEOUT_MS
  })
}

/** 匹配历史（GET /api/v1/matches）。 */
export function listMatches(params: {
  page?: number
  pageSize?: number
  jobId?: number
}): Promise<MatchPage> {
  return request<MatchPage>({ url: '/matches', method: 'get', params })
}

/** 报告详情（GET /api/v1/matches/{id}）。 */
export function getMatch(matchId: number): Promise<MatchDetail> {
  return request<MatchDetail>({ url: `/matches/${matchId}`, method: 'get' })
}
