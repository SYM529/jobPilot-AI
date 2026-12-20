/**
 * 人工审批 API 客户端（E.6-D）。
 *
 * 边界（与后端 E.6-C 契约一致）：
 * - 所有数据来自真实 API，无模拟数据、无乐观更新；
 * - 审批记录的持久化状态以服务端返回为准：`memory` 模式为
 *   `persistence=in_memory / reliable=false`，`jdbc` 模式为 `database / true`；
 *   页面必须按返回值如实提示，不得展示为已完成投递；
 * - **不提供消费（consume）入口**：当前系统没有投递/发送能力，
 *   "消费审批"在本阶段没有真实执行动作，前端不得暴露该按钮（E.6-D 严格禁止项）。
 */

import { request } from './http'

/** 可靠性响应头（E.6-C1：审批路径成功与错误响应均携带）。 */
export const APPROVAL_HEADER_PERSISTENCE = 'X-JobPilot-Approval-Persistence'
export const APPROVAL_HEADER_RELIABLE = 'X-JobPilot-Approval-Reliable'

/** 审批记录（后端 ApprovalView 同名字段）。 */
export interface ApprovalView {
  id: number
  applicationId: number
  applicationVersionId: number
  /** resume / cover / greeting / reply */
  contentType: string
  versionNo: number
  contentHash: string
  /** approved / voided / consumed */
  status: string
  approvedAt: string
  consumedAt: string | null
  expiresAt: string | null
  createdAt: string
  /** 持久化承载：in_memory（内存模式）/ database（JDBC 模式）。 */
  persistence: string
  /** 对应模式下审批记录是否已持久化（memory=false / jdbc=true）。 */
  reliable: boolean
  notice: string
}

/** 审批审计条目。 */
export interface ApprovalAuditEntry {
  sequence: number
  action: string
  entityType: string
  entityId: number
  contentHash: string | null
  at: string
  reason: string | null
}

/** 审批状态文案。 */
export const approvalStatusLabels: Record<string, string> = {
  approved: '已批准',
  // 与材料列表（api/applications.ts materialApprovalText）保持同一文案，
  // 同一后端状态 voided 不允许在不同页面显示成两个含义。
  voided: '已作废',
  consumed: '已消费'
}

/** 审计动作文案。 */
export const auditActionLabels: Record<string, string> = {
  approval_request: '发起批准',
  approval_void: '作废/撤销',
  approval_consume: '消费',
  approval_reject: '拒绝'
}

/** 审批相关错误码 → 可读文案（不改变后端语义，仅做展示映射）。 */
export function approvalErrorText(error: { code: number | null; message: string }): string {
  switch (error.code) {
    case 40910:
      return '该审批已消费或已作废，不能重复使用'
    case 42208:
      return '审批绑定的材料版本或内容已变化，请对当前版本重新审批'
    case 42209:
      return '该审批已过期，请重新审批'
    case 42210:
      return '已有更新的材料版本，旧审批不能授权当前材料'
    case 42216:
      return '当前版本正文为空，无法批准；请先生成或填写材料内容'
    case 40411:
      return '审批记录不存在，或不属于当前账号'
    case 40409:
      return '申请不存在，或不属于当前账号'
    case 40001:
      return '请求参数不合法'
    default:
      return error.message
  }
}

/** 某申请的审批列表（新→旧）。 */
export async function listApprovals(applicationId: number): Promise<ApprovalView[]> {
  return request<ApprovalView[]>({
    method: 'get',
    url: `/applications/${applicationId}/approvals`
  })
}

/** 用户主动批准某个材料版本（哈希由服务端版本记录取得，前端不传）。 */
export async function approveVersion(
  applicationId: number,
  versionId: number,
  expiresAt?: string | null
): Promise<ApprovalView> {
  return request<ApprovalView>({
    method: 'post',
    url: `/applications/${applicationId}/approvals`,
    data: { versionId, expiresAt: expiresAt ?? null }
  })
}

/** 撤销尚未消费的批准。 */
export async function voidApproval(approvalId: number): Promise<ApprovalView> {
  return request<ApprovalView>({
    method: 'post',
    url: `/approvals/${approvalId}/void`
  })
}

/** 某审批的审计轨迹（只展示允许公开的字段）。 */
export async function listApprovalAudit(approvalId: number): Promise<ApprovalAuditEntry[]> {
  return request<ApprovalAuditEntry[]>({
    method: 'get',
    url: `/approvals/${approvalId}/audit`
  })
}
