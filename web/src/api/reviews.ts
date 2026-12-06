/**
 * 人工复核 API 客户端（E.20-H）。
 *
 * 对接 E.20-F/F-S/G 的后端：
 * - `POST /api/v1/claim-reviews`（发起复核）
 * - `GET  /api/v1/claim-reviews`（列表，status/page/pageSize）
 * - `GET  /api/v1/claim-reviews/{taskId}`（详情 = 任务 + 历史）
 * - `GET  /api/v1/claim-reviews/{taskId}/records`（历史）
 * - `POST /api/v1/claim-reviews/{taskId}/records`（提交结论）
 *
 * 边界：
 * - userId 由服务端认证上下文决定，客户端不传、不存；
 * - revision 由服务端推导（提交 DTO 只有 status/note，方案 A 无幂等键）；
 * - 只有真实 200 才更新本地状态——复核是否落库以服务端为准，
 *   绝不做"本地先改成已复核"的乐观更新。
 */

import { request } from './http'

/** 复核任务（与后端 TaskView 字段一一对应）。 */
export interface ReviewTask {
  taskId: number
  /** pending / reviewed / needs_update */
  status: string
  claimFamilyId: string
  /** 材料引用定格的那条事实版本（不是族当前版本）。 */
  claimId: string
  claimVersionNo: number
  applicationId: number
  applicationVersionId: number
  materialVersionNo: number
  note: string | null
  reviewedBy: number | null
  reviewedAt: string | null
  revision: number
  createdAt: string
  updatedAt: string
}

/** 一条复核历史记录（RecordView；revision 由服务端推导，前端只展示）。 */
export interface ReviewRecord {
  recordId: number
  revision: number
  status: string
  note: string | null
  reviewedBy: number
  createdAt: string
}

/**
 * 详情 = 任务 + 历史 + 族最新版本。
 *
 * `familyLatestVersionNo` 来自服务端 `currentOfFamily()`（排除软删的实时口径）；
 * 前端不得用任何本地列表自行推算——findByFamily 类接口返回含软删行，
 * max(versionNo) 可能与当前版本不一致（E.20-H-R 检查项 A）。
 * 族不存在或全部软删时为 null，前端显示"不可用"而不是猜测。
 */
export interface ReviewDetail {
  task: ReviewTask
  records: ReviewRecord[]
  familyLatestVersionNo: number | null
}

/** 分页列表。 */
export interface ReviewPage {
  items: ReviewTask[]
  total: number
  page: number
  pageSize: number
}

/** 发起复核入参（四个 id 全部必填，服务端会逐一回查真实性）。 */
export interface CreateReviewInput {
  claimFamilyId: string
  claimId: string
  applicationId: number
  applicationVersionId: number
}

/** 复核结论：只有两种合法取值（pending 不是结论）。 */
export type ReviewConclusion = 'reviewed' | 'needs_update'

/** 取复核任务列表（按状态可选过滤）。 */
export async function listReviews(
  status: 'pending' | 'reviewed' | 'needs_update' | null,
  page: number,
  pageSize: number
): Promise<ReviewPage> {
  return request<ReviewPage>({
    method: 'get',
    url: '/claim-reviews',
    params: {
      status: status ?? undefined,
      page,
      pageSize
    }
  })
}

/** 取单个复核任务详情（含历史）。 */
export async function getReview(taskId: number): Promise<ReviewDetail> {
  return request<ReviewDetail>({
    method: 'get',
    url: `/claim-reviews/${taskId}`
  })
}

/** 取复核历史（独立端点；详情已含 records，供"只刷新历史"场景使用）。 */
export async function listReviewRecords(taskId: number): Promise<ReviewRecord[]> {
  return request<ReviewRecord[]>({
    method: 'get',
    url: `/claim-reviews/${taskId}/records`
  })
}

/** 提交复核结论（说明可选；服务端推导 revision 并处理并发）。 */
export async function submitReview(
  taskId: number,
  conclusion: ReviewConclusion,
  note: string | null
): Promise<ReviewDetail> {
  return request<ReviewDetail>({
    method: 'post',
    url: `/claim-reviews/${taskId}/records`,
    data: {
      status: conclusion,
      note: note === null || note.trim().length === 0 ? null : note
    }
  })
}

/** 发起人工复核（返回新建任务；40912 表示该目标已有待复核任务）。 */
export async function createReview(input: CreateReviewInput): Promise<ReviewTask> {
  return request<ReviewTask>({
    method: 'post',
    url: '/claim-reviews',
    data: {
      claimFamilyId: input.claimFamilyId,
      claimId: input.claimId,
      applicationId: input.applicationId,
      applicationVersionId: input.applicationVersionId
    }
  })
}
