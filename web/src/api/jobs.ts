/**
 * 职位 API 客户端（E.3-B）。
 *
 * 边界：凭据由 http.ts 统一注入；服务端返回什么就展示什么（不做本地假成功）；
 * provenance（字段来源）由后端提供，前端只展示，不推断、不改写。
 */

import { request } from './http'

/** 列表项。 */
export interface JobSummary {
  id: number
  title: string
  company: string
  location: string | null
  lifecycleStatus: string
  createdAt: string
  updatedAt: string
}

/** 字段来源元数据（后端只下发元数据，不含字段值）。 */
export interface JobProvenanceItem {
  field: string
  sourceType: string
  sourceRef: string | null
  versionNo: number
  changedAt: string
}

/** 详情。 */
export interface JobDetail extends JobSummary {
  salaryText: string | null
  jdText: string | null
  sourcePlatform: string
  sourceUrl: string | null
  firstSeen: string
  lastSeen: string
  provenance: JobProvenanceItem[]
}

/** 分页包络（api-convention §6）。 */
export interface JobPage {
  items: JobSummary[]
  page: number
  pageSize: number
  total: number
  totalPages: number
}

/** 新建/整体更新请求体（不含 userId 等系统字段）。 */
export interface JobWritePayload {
  title: string
  company: string
  location: string | null
  salaryText: string | null
  jdText: string
  sourcePlatform: string | null
  sourceUrl: string | null
  lifecycleStatus?: string | null
}

export async function listJobs(params: {
  page?: number
  pageSize?: number
  sort?: string
  status?: string
  /** E.11 / E11-2：职位名或公司名包含匹配（后端执行，转义 LIKE 通配符）。 */
  keyword?: string
}): Promise<JobPage> {
  return request<JobPage>({ method: 'get', url: '/jobs', params })
}

/** JD 文件提取结果（只提取文本，不创建职位）。 */
export interface JdExtractionResult {
  text: string
  fileType: string
}

/**
 * 从 PDF/DOCX/TXT 提取 JD 文本。
 *
 * 服务端只做校验与文本提取，不保存原件、不创建职位；用户核对后仍需调用
 * `createJob` 才写入职位库。
 */
export async function extractJdFile(file: File): Promise<JdExtractionResult> {
  const form = new FormData()
  form.append('file', file)
  return request<JdExtractionResult>({
    method: 'post',
    url: '/jobs/jd-extraction',
    data: form,
    headers: { 'Content-Type': 'multipart/form-data' },
    timeout: 60_000
  })
}

/** JD 网页链接导入结果（只提取文本，不创建职位）。 */
export interface JdUrlImportResult {
  text: string
  sourceUrl: string
  truncated: boolean
}

/**
 * 从网页链接导入 JD 文本（服务端抓取公开网页正文，SSRF 防护内建）。
 * 只提取文本，不创建职位；用户核对后仍需调用 `createJob` 才写入职位库。
 */
export async function importJdFromUrl(url: string): Promise<JdUrlImportResult> {
  return request<JdUrlImportResult>({
    method: 'post',
    url: '/jobs/jd-from-url',
    data: { url },
    timeout: 60_000
  })
}

/** 公开职位源候选（P1-6，RemoteOK）：不含 JD 全文；roughScore 是关键词粗排分，不是正式匹配分。 */
export interface JobSourceCandidate {
  candidateId: string
  sourceJobId: string
  title: string
  company: string
  location: string | null
  salaryText: string | null
  tags: string[]
  postedAt: string
  sourceUrl: string | null
  excerpt: string
  matchedKeywords: string[]
  roughScore: number
}

/** 公开职位源搜索结果（notice 为服务端固定声明：粗排非正式匹配分、不自动投递）。 */
export interface JobSourceSearchResult {
  source: string
  keywords: string[]
  fetchedCount: number
  returnedCount: number
  candidates: JobSourceCandidate[]
  notice: string
}

/**
 * 从 RemoteOK 公开职位源搜索职位（P1-6；只读、关键词粗排）。
 * 服务端只请求硬编码的 remoteok.com，外部不可用时返回 503，不伪造结果。
 */
export async function searchRemoteOkJobs(
  keywords: string,
  limit = 20
): Promise<JobSourceSearchResult> {
  return request<JobSourceSearchResult>({
    method: 'get',
    url: '/job-source/remoteok/search',
    params: { keywords, limit },
    timeout: 60_000
  })
}

/**
 * 把候选导入为当前用户的职位（P1-6）。
 * 复用既有职位创建校验/去重/字段来源；不会自动创建申请/匹配，也不会自动投递。
 */
export async function importRemoteOkJob(candidateId: string): Promise<JobDetail> {
  return request<JobDetail>({
    method: 'post',
    url: '/job-source/remoteok/import',
    data: { candidateId },
    timeout: 60_000
  })
}

export async function createJob(payload: JobWritePayload): Promise<JobDetail> {
  return request<JobDetail>({ method: 'post', url: '/jobs', data: payload })
}

export async function getJob(jobId: number): Promise<JobDetail> {
  return request<JobDetail>({ method: 'get', url: `/jobs/${jobId}` })
}

export async function updateJob(jobId: number, payload: JobWritePayload): Promise<JobDetail> {
  return request<JobDetail>({ method: 'put', url: `/jobs/${jobId}`, data: payload })
}

export async function updateJobStatus(jobId: number, status: string): Promise<JobDetail> {
  return request<JobDetail>({
    method: 'put',
    url: `/jobs/${jobId}/status`,
    data: { status }
  })
}
