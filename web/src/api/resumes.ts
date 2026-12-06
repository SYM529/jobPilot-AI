/**
 * 简历 API 客户端（E.3-A，E.12 扩展只读视图与证据关联）。
 *
 * 边界：
 * - 上传使用 multipart（file + 可选 title）；access token 由 http.ts 统一注入；
 * - 解析结果由后端返回（source=parse），人工修改产生新版本（source=user_edit），
 *   前端不做任何"本地假装成功"；
 * - 版本统计（versionCount / latestVersionNo / lastVersionAt）与证据统计
 *   （evidenceCount / claimCount）都是**服务端聚合结果**，前端不自行推算；
 * - 证据与事实只读展示，前端不构造 claimId / evidenceId / 定位信息；
 * - 错误（40001/41501/40903/40403/40404/50301）由调用方按 ApiError 处理。
 */

import { request } from './http'

/** 简历列表项。 */
export interface ResumeSummary {
  id: number
  title: string
  fileType: string
  parseStatus: string
  currentVersionId: number | null
  createdAt: string
  /** 版本总数（服务端聚合；无版本为 0）。 */
  versionCount: number
  /** 最大版本号；无版本时为 null（不是 0）。 */
  latestVersionNo: number | null
  /** 最近一次版本创建时间；无版本时为 null。注意：模型没有 updated_at。 */
  lastVersionAt: string | null
}

/** 版本详情。 */
export interface ResumeVersionDetail {
  id: number
  versionNo: number
  source: string
  createdAt: string
  content: string
}

/** 版本列表项。 */
export interface ResumeVersionSummary {
  id: number
  versionNo: number
  source: string
  fileType: string
  /** 是否当前版本（由服务端 current_version_id 决定，前端不按版本号推断）。 */
  current: boolean
  /** 该版本当前有效证据条数。 */
  evidenceCount: number
  /** 这些证据指向的不同事实数。 */
  claimCount: number
  createdAt: string
}

/** 简历详情（含当前版本；解析失败时 currentVersion 为 null）。 */
export interface ResumeDetail extends ResumeSummary {
  currentVersion: ResumeVersionDetail | null
}

/** 证据定位四要素（paragraph 1-based，可为 null；page 可为 null）。 */
export interface ResumeEvidenceLocator {
  page: number | null
  paragraph: number | null
  charStart: number
  charEnd: number
}

/** 证据（只含被引用的片段，不是整份简历）。 */
export interface ResumeVersionEvidence {
  evidenceId: string
  evidenceType: string
  evidenceText: string
  locator: ResumeEvidenceLocator | null
  /** 该证据锚定的简历版本（用户陈述证据为 null）。 */
  resumeVersionId: number | null
  statementSource: string | null
  statedAt: string | null
  createdAt: string
  /** page 与 paragraph 都有值才算定位完整；不完整不等于证据无效。 */
  locatorComplete: boolean
}

/** 某版本支撑的一条事实 + 它在该版本上的证据。 */
export interface ResumeVersionClaim {
  claimId: string
  claimFamilyId: string
  versionNo: number
  claimType: string
  claimText: string
  sourceType: string
  verificationStatus: string
  confidence: number | null
  identityStatus: string
  /** true = 身份待定：不参与验证/匹配/生成，页面必须区别显示。 */
  pendingIdentity: boolean
  evidence: ResumeVersionEvidence[]
}

/** 上传（multipart）。返回 201 详情：解析失败时 parseStatus=failed 且 currentVersion=null。 */
export async function uploadResume(file: File, title?: string): Promise<ResumeDetail> {
  const form = new FormData()
  form.append('file', file)
  if (title && title.trim().length > 0) {
    form.append('title', title.trim())
  }
  return request<ResumeDetail>({
    method: 'post',
    url: '/resumes',
    data: form,
    // axios 在浏览器端检测到 FormData 时会移除该头并让浏览器补 boundary
    headers: { 'Content-Type': 'multipart/form-data' },
    timeout: 60_000
  })
}

export async function listResumes(): Promise<ResumeSummary[]> {
  return request<ResumeSummary[]>({ method: 'get', url: '/resumes' })
}

export async function getResume(resumeId: number): Promise<ResumeDetail> {
  return request<ResumeDetail>({ method: 'get', url: `/resumes/${resumeId}` })
}

export async function listVersions(resumeId: number): Promise<ResumeVersionSummary[]> {
  return request<ResumeVersionSummary[]>({ method: 'get', url: `/resumes/${resumeId}/versions` })
}

export async function getVersion(resumeId: number, versionId: number): Promise<ResumeVersionDetail> {
  return request<ResumeVersionDetail>({
    method: 'get',
    url: `/resumes/${resumeId}/versions/${versionId}`
  })
}

/**
 * 某版本当前支撑的事实与证据（只读，E.12 / E12-5）。
 *
 * 空数组表示"该版本还没有被任何事实引用"，不代表解析失败或事实无效。
 */
export async function listVersionClaims(
  resumeId: number,
  versionId: number
): Promise<ResumeVersionClaim[]> {
  return request<ResumeVersionClaim[]>({
    method: 'get',
    url: `/resumes/${resumeId}/versions/${versionId}/claims`
  })
}

/** 人工修改：追加新版本（source=user_edit），返回新版本详情。 */
export async function updateVersionContent(
  resumeId: number,
  versionId: number,
  content: string
): Promise<ResumeVersionDetail> {
  return request<ResumeVersionDetail>({
    method: 'put',
    url: `/resumes/${resumeId}/versions/${versionId}/content`,
    data: { content }
  })
}
