/**
 * 事实库 API 客户端（E.4-D）。
 *
 * 边界：凭据由 http.ts 统一注入；服务端返回什么就展示什么。
 * 确认/拒绝只有真实 200 才算成功——不做"本地先改成已确认"的乐观更新，
 * 因为这里的状态直接决定"这条事实会不会被用于匹配"。
 */

import { request } from './http'

/** 证据定位四要素（与后端 locator JSON 键一致）。 */
export interface ClaimLocator {
  page: number | null
  /** E.9-R2：1-based，且允许为 null（表示无法可靠归属段落，不是"数据损坏"）。 */
  paragraph: number | null
  charStart: number
  charEnd: number
}

/** 证据。 */
export interface ClaimEvidence {
  evidenceId: string
  evidenceType: string
  evidenceText: string
  locator: ClaimLocator | null
  /** 简历摘录证据锚定的版本（E.5-E：来源追溯；用户陈述为 null）。 */
  resumeVersionId: number | null
  statementSource: string | null
  statedAt: string | null
  createdAt: string
  /** 非 null 表示已被替代（历史证据，仅用于追溯）。 */
  supersededByEvidenceId: string | null
}

/** 事实版本。 */
export interface ClaimVersion {
  claimId: string
  claimFamilyId: string
  versionNo: number
  claimType: string
  claimText: string
  sourceType: string
  verificationStatus: string
  confidence: number | null
  latest: boolean
  createdAt: string
  updatedAt: string
}

/** 详情。 */
export interface ClaimDetail {
  claim: ClaimVersion
  versions: ClaimVersion[]
  evidence: ClaimEvidence[]
  identityStatus: string
  pendingIdentity: boolean
}

/** 列表项。 */
export interface ClaimItem {
  claimId: string
  claimFamilyId: string
  versionNo: number
  claimType: string
  claimText: string
  sourceType: string
  verificationStatus: string
  /** E.13：身份状态（confirmed / pending_identity），来自服务端配置端口，不是数据库列。 */
  identityStatus: string
  /** E.13：true = 身份待定，不参与验证/匹配/生成，也不能确认。 */
  pendingIdentity: boolean
  createdAt: string
}

export interface ClaimListPage {
  items: ClaimItem[]
  page: number
  pageSize: number
  total: number
  totalPages: number
}

export async function listClaims(params: {
  page?: number
  pageSize?: number
  status?: string
  /** E.5-B：按"当前证据锚定的简历版本"过滤。 */
  resumeVersionId?: number
}): Promise<ClaimListPage> {
  return request<ClaimListPage>({ method: 'get', url: '/claims', params })
}

export async function getClaim(claimId: string): Promise<ClaimDetail> {
  return request<ClaimDetail>({ method: 'get', url: `/claims/${encodeURIComponent(claimId)}` })
}

/**
 * 身份待定工作区（E.13 / E13-5，只读）。
 *
 * 返回"当前账号下处于 pending_identity 的族"各自的最新版本。
 * 这些事实不参与正常验证、匹配与生成；本接口**没有**解除待定的能力
 * （身份判定与承载方式尚无正式裁决，前端也不得伪造这样一个按钮）。
 */
export async function listPendingIdentityClaims(): Promise<ClaimItem[]> {
  return request<ClaimItem[]>({ method: 'get', url: '/claims/pending-identity' })
}

export async function submitClaim(payload: {
  claimType: string
  claimText: string
}): Promise<ClaimDetail> {
  return request<ClaimDetail>({ method: 'post', url: '/claims', data: payload })
}

export async function updateClaimContent(claimId: string, claimText: string): Promise<ClaimDetail> {
  return request<ClaimDetail>({
    method: 'put',
    url: `/claims/${encodeURIComponent(claimId)}/content`,
    data: { claimText }
  })
}

export async function confirmClaim(claimId: string): Promise<ClaimDetail> {
  return request<ClaimDetail>({
    method: 'post',
    url: `/claims/${encodeURIComponent(claimId)}/confirmation`
  })
}

export async function rejectClaim(claimId: string): Promise<ClaimDetail> {
  return request<ClaimDetail>({
    method: 'post',
    url: `/claims/${encodeURIComponent(claimId)}/rejection`
  })
}

// ------------------------------------------------------------------
// E.5-E：证据定位 + 批量审核
// ------------------------------------------------------------------

/** 证据定位四要素。 */
export interface EvidenceLocatorView {
  page: number | null
  /** 1-based，可为 null（E.9-R2）；展示时不得折算成 0 或猜测段落。 */
  paragraph: number | null
  charStart: number
  charEnd: number
}

/** 证据定位结果（只含真实保存的数据；不可定位时如实给原因）。 */
export interface EvidenceLocation {
  evidenceId: string
  evidenceType: string
  evidenceText: string
  claimId: string
  claimFamilyId: string
  verificationStatus: string | null
  statementSource: string | null
  resumeVersionId: number | null
  resumeId: number | null
  resumeTitle: string | null
  versionNo: number | null
  locator: EvidenceLocatorView | null
  locatable: boolean
  failureReason: string | null
  contextText: string | null
  excerptStartInContext: number
  excerptEndInContext: number
  contentLength: number | null
}

/** 定位失败原因 → 展示文案（不美化、不猜测）。 */
export function locationFailureText(reason: string): string {
  const map: Record<string, string> = {
    user_statement: '用户确认陈述没有简历原文锚点（原始陈述见下方追溯信息）',
    version_not_found: '证据锚定的简历版本不存在或不可用（可能已被删除）',
    offset_out_of_range: '证据字符偏移超出该版本原文范围，无法定位（历史数据问题）',
    content_changed: '该版本原文与证据不再逐字一致，无法安全定位'
  }
  return map[reason] ?? `定位失败：${reason}`
}

/** 证据定位：简历摘录 → 原文上下文与高亮；用户陈述 → Claim 追溯。 */
export async function getEvidenceLocation(evidenceId: string): Promise<EvidenceLocation> {
  return request<EvidenceLocation>({
    method: 'get',
    url: `/claims/evidence/${encodeURIComponent(evidenceId)}/location`
  })
}

/** 批量审核逐条结果。 */
export interface BatchReviewItem {
  claimId: string
  success: boolean
  errorCode: number | null
  message: string | null
  verificationStatus: string | null
}

/** 批量审核结果（部分成功如实呈现）。 */
export interface BatchReviewResult {
  action: string
  requested: number
  succeeded: number
  failed: number
  results: BatchReviewItem[]
}

/**
 * 批量确认/拒绝：逐条走服务端单条语义（状态机、审计、CAS 不变），
 * 部分成功时逐条反馈，失败条目保留原状态。
 */
export async function batchReviewClaims(
  action: 'confirm' | 'reject',
  claimIds: string[]
): Promise<BatchReviewResult> {
  return request<BatchReviewResult>({
    method: 'post',
    url: '/claims/batch-review',
    data: { action, claimIds }
  })
}

/**
 * 事实影响面（E.20-C）：这条事实被哪些材料引用过。
 *
 * <p>按**事实族**匹配（不是 claimId 字符串相等）：同一族的历史版本也可能被旧材料引用，
 * 这些正是"改这条事实会影响谁"最需要看见的部分。
 * `unreadableRefCount` 是指向已不可读事实版本的引用数——无法判定归属，
 * 服务端如实计数而不是猜。
 */
export interface ClaimUsage {
  applicationId: number
  jobTitle: string | null
  company: string | null
  versionId: number
  versionNo: number
  /** resume / cover / greeting / reply */
  kind: string
  /** 是否为该（申请, 材料类型）的当前版本 */
  currentVersion: boolean
  /** approved / voided / consumed；null = 尚无审批（不靠版本新旧推断） */
  approvalStatus: string | null
  /** 派生信号：APPROVED 且已过期 */
  approvalExpired: boolean
  /** 引用快照里记录的事实版本级 ID（引用当时定格） */
  claimId: string
  /** 该事实版本的 versionNo */
  claimVersionNo: number
  /** 该引用是否指向事实族当前版本（false = 仍引用旧版本，不等于事实错误） */
  referencesCurrentClaimVersion: boolean
  /** primary / supporting */
  role: string
  bulletIndex: number
  versionCreatedAt: string
}

export interface ClaimUsageReport {
  claimId: string
  claimFamilyId: string
  claimVersionNo: number
  claimText: string
  /** 身份待定：不参与生成，但历史材料可能引用过，展示时必须标注 */
  pendingIdentity: boolean
  /** 事实族当前有效版本的 claimId 与 versionNo（用于区分当前/旧版本引用） */
  familyCurrentClaimId: string
  familyCurrentVersionNo: number
  totalUsages: number
  versionCount: number
  applicationCount: number
  /** 落在当前「材料」版本上的引用数 */
  currentVersionUsages: number
  /** 引用指向当前「事实」版本的条数 */
  currentClaimVersionUsages: number
  /** 仍指向事实旧版本的条数（不等于错误，需人工判断） */
  staleClaimVersionUsages: number
  /** 落在已批准材料版本上的引用数 */
  approvedUsages: number
  /** 落在历史（非当前）材料版本上的引用数 */
  historicalUsages: number
  unreadableRefCount: number
  usages: ClaimUsage[]
  note: string | null
}

/** 取某条事实的影响面（只读；不触发任何写入）。 */
export async function getClaimUsages(claimId: string): Promise<ClaimUsageReport> {
  return request<ClaimUsageReport>({
    method: 'get',
    url: `/claims/${encodeURIComponent(claimId)}/usages`
  })
}
