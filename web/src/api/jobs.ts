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
